package mchorse.blockbuster.recording.dynamx;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import fr.dynamx.api.entities.IModuleContainer;
import fr.dynamx.api.physics.IPhysicsWorld;
import fr.dynamx.common.DynamXContext;
import fr.dynamx.common.entities.PhysicsEntity;
import fr.dynamx.common.entities.modules.SeatsModule;
import fr.dynamx.common.physics.entities.AbstractEntityPhysicsHandler;
import net.minecraft.entity.Entity;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Fuehrt ein DynamX-Fahrzeug beim Abspielen kinematisch auf der aufgenommenen Bahn.
 *
 * <p>Bisher wurden nur die Steuertasten wiedergegeben, und die Physik fuhr daraus ihre
 * eigene Linie - je schneller, desto weiter daneben. Ein vanilla setPosition hilft nicht:
 * DynamX ueberschreibt die Minecraft-Position jeden Tick aus physicsPosition
 * (PhysicsEntity.updateMinecraftPos). Deshalb wird der Koerper hier kinematisch gemacht und
 * die aufgenommene Transform direkt ueber die Physik-API gesetzt, genau so, wie DynamX selbst
 * ein gegriffenes Objekt fuehrt (MoveObjects.preUpdatePhysics).</p>
 *
 * <p>Referenziert DynamX- und jme3-Typen direkt. Nur nach DynamXCompat.isAvailable()
 * aufrufen - ohne DynamX wird die Klasse dann nie geladen.</p>
 *
 * <p>Alle Tabellen gibt es je Seite doppelt: Entity.equals vergleicht nur die Entity-ID, und
 * im Einzelspieler teilen sich Server- und Client-Fahrzeug dieselbe ID.</p>
 */
public final class DynamXVehiclePin
{
    /** Letzte gepinnte Position je Fahrzeug, fuer die Geschwindigkeit. [0] = Server, [1] = Client */
    @SuppressWarnings("unchecked")
    private static final Map<Entity, float[]>[] LAST = new Map[] {new WeakHashMap<Entity, float[]>(), new WeakHashMap<Entity, float[]>()};

    /** Welcher Actor gerade welches Fahrzeug fuehrt. */
    @SuppressWarnings("unchecked")
    private static final Map<Entity, Entity>[] DRIVEN = new Map[] {new WeakHashMap<Entity, Entity>(), new WeakHashMap<Entity, Entity>()};

    /**
     * Fahrer ausgestiegen: Fahrzeug bleibt kinematisch genau dort stehen, wo es zuletzt
     * gefuehrt wurde, bis wieder jemand faehrt. MWRP-Schalter fix_bbfahrerhalt.
     *
     * <p>Vorher ging das Auto beim Aussteigen sofort an die Physik zurueck - und flog
     * dabei durch die Luft.</p>
     */
    public static volatile boolean holdOnDriverExit = !Boolean.getBoolean("blockbuster.holdOnDriverExit.off");

    /** MWRP fix_bbhaltserver: Client haelt ein festgehaltenes Auto an der Server-Lage. */
    public static volatile boolean followServerWhileHeld = !Boolean.getBoolean("blockbuster.followServerWhileHeld.off");

    /** Name des Fahrzeugs aus dem DynamX-Pack, sonst null. Nur aufrufen, wenn DynamX da ist. */
    public static String vehicleName(net.minecraft.entity.Entity entity)
    {
        if (entity instanceof fr.dynamx.common.entities.BaseVehicleEntity)
        {
            fr.dynamx.common.contentpack.type.vehicle.ModularVehicleInfo info = ((fr.dynamx.common.entities.BaseVehicleEntity<?>) entity).getPackInfo();

            return info == null ? null : info.getName();
        }

        return null;
    }

    /** Ticks, ueber die ein festgehaltenes Auto beim Wiedereinsteigen auf die Aufnahme gleitet. */
    private static final int BLEND_TICKS = 10;

    /**
     * Festgehaltene Fahrzeuge je UUID: Pose {x, y, z, qx, qy, qz, qw}.
     *
     * <p>Nach UUID, nicht nach Entity: Fliegt man aus dem Chunk und zurueck, baut der
     * Client das Auto (und den Actor) als neues Objekt auf. Am alten Objekt haengend ging
     * das Festhalten verloren, ein Beifahrer zog das Auto kurz auf seine eigene Bahn und
     * der Server setzte es danach zurueck.</p>
     */
    @SuppressWarnings("unchecked")
    private static final Map<UUID, float[]>[] HELD = new Map[] {new HashMap<UUID, float[]>(), new HashMap<UUID, float[]>()};

    /** Welcher ausgestiegene Fahrer (UUID) welches Fahrzeug (UUID) festhaelt. */
    @SuppressWarnings("unchecked")
    private static final Map<UUID, UUID>[] HOLDER = new Map[] {new HashMap<UUID, UUID>(), new HashMap<UUID, UUID>()};

    /** Zuletzt gefundenes Objekt je festgehaltener UUID. */
    @SuppressWarnings("unchecked")
    private static final Map<UUID, Entity>[] HELD_ENTITY = new Map[] {new HashMap<UUID, Entity>(), new HashMap<UUID, Entity>()};

    /** Uebergang nach dem Festhalten: {dx, dy, dz, qx, qy, qz, qw, restliche Ticks}. */
    @SuppressWarnings("unchecked")
    private static final Map<Entity, float[]>[] BLEND = new Map[] {new WeakHashMap<Entity, float[]>(), new WeakHashMap<Entity, float[]>()};

    private static boolean conventionChecked;
    private static boolean warned;

    private DynamXVehiclePin()
    {}

    private static int side(Entity entity)
    {
        return entity.world.isRemote ? 1 : 0;
    }

    /**
     * Aufnahme: Transform des Fahrzeugs als {x, y, z, qx, qy, qz, qw}, oder null.
     *
     * <p>Gelesen werden die Werte, die DynamX im Minecraft-Thread gerade gesetzt hat
     * (posX/Y/Z und renderRotation, beide aus updateMinecraftPos), damit nichts halb vom
     * Physik-Thread geschrieben ist.</p>
     */
    public static float[] readTransform(Entity vehicle)
    {
        if (!(vehicle instanceof PhysicsEntity))
        {
            return null;
        }

        PhysicsEntity<?> entity = (PhysicsEntity<?>) vehicle;
        Quaternion rotation = entity.renderRotation;

        checkConvention(entity, rotation);

        return new float[] {(float) entity.posX, (float) entity.posY, (float) entity.posZ,
            rotation.getX(), rotation.getY(), rotation.getZ(), rotation.getW()};
    }

    /**
     * Abspielen: Fahrzeug kinematisch auf die aufgenommene Transform setzen.
     */
    public static void pin(Entity actor, Entity vehicle, float x, float y, float z, float qx, float qy, float qz, float qw)
    {
        if (!(vehicle instanceof PhysicsEntity))
        {
            return;
        }

        PhysicsEntity<?> entity = (PhysicsEntity<?>) vehicle;
        int side = side(vehicle);

        if (!steers(actor, vehicle, side))
        {
            if (DRIVEN[side].get(actor) == vehicle)
            {
                DRIVEN[side].remove(actor);
            }

            return;
        }

        float[] held = HELD[side].remove(vehicle.getUniqueID());

        if (held != null)
        {
            HOLDER[side].values().remove(vehicle.getUniqueID());
            HELD_ENTITY[side].remove(vehicle.getUniqueID());

            float dx = held[0] - x;
            float dy = held[1] - y;
            float dz = held[2] - z;
            float d2 = dx * dx + dy * dy + dz * dz;

            /* Weiterfahren ohne Ruck: steht das Auto ein Stueck neben dem Punkt, an dem
             * die Aufnahme weitermacht, gleitet es in wenigen Ticks hinueber. Weit
             * daneben (Sprung im Zeitstrahl) gilt die Aufnahme sofort. */
            if (d2 < 100F)
            {
                BLEND[side].put(vehicle, new float[] {dx, dy, dz, held[3], held[4], held[5], held[6], BLEND_TICKS});
            }
        }

        float[] blend = BLEND[side].get(vehicle);

        if (blend != null)
        {
            float k = blend[7] / (BLEND_TICKS + 1F);

            x += blend[0] * k;
            y += blend[1] * k;
            z += blend[2] * k;

            /* Normalisierte lineare Mischung - fuer die kleinen Winkel hier genug.
             * Die jme3-Quaternion in DynamX hat kein slerp. */
            float sign = qx * blend[3] + qy * blend[4] + qz * blend[5] + qw * blend[6] < 0 ? -1F : 1F;
            float mx = qx + (sign * blend[3] - qx) * k;
            float my = qy + (sign * blend[4] - qy) * k;
            float mz = qz + (sign * blend[5] - qz) * k;
            float mw = qw + (sign * blend[6] - qw) * k;
            float len = (float) Math.sqrt(mx * mx + my * my + mz * mz + mw * mw);

            if (len > 1.0E-6F)
            {
                qx = mx / len;
                qy = my / len;
                qz = mz / len;
                qw = mw / len;
            }

            if (--blend[7] <= 0)
            {
                BLEND[side].remove(vehicle);
            }
        }

        float[] previous = LAST[side].get(vehicle);
        Vector3f velocity = new Vector3f();

        if (previous != null)
        {
            float dx = x - previous[0];
            float dy = y - previous[1];
            float dz = z - previous[2];

            /* Unter zehn Bloecken ist es Fahrt, darueber ein Sprung im Zeitstrahl.
             * Die Geschwindigkeit braucht DynamX fuer Tacho, Motorklang und Raddrehung. */
            if (dx * dx + dy * dy + dz * dz < 100F)
            {
                velocity.set(dx * 20F, dy * 20F, dz * 20F);
            }
        }

        LAST[side].put(vehicle, new float[] {x, y, z, qx, qy, qz, qw});
        DRIVEN[side].put(actor, vehicle);

        apply(entity, new Vector3f(x, y, z), new Quaternion(qx, qy, qz, qw), velocity, true);

        /* Die Minecraft-Felder sofort im Spiel-Thread setzen, nicht erst wenn der
         * Physik-Thread den Auftrag abarbeitet.
         *
         * DynamX liest die Fahrzeugposition jeden Tick aus der Physik
         * (updateMinecraftPos). Der Physik-Thread laeuft aber in eigenem Takt: kam er
         * nicht mit, stand das Auto einen Tick still und sprang danach doppelt weit -
         * das war das Zuckeln. Gezeichnet wird zwischen prevPos und pos interpoliert,
         * und beides stimmt jetzt Tick fuer Tick mit der Aufnahme ueberein. Der Pin
         * oben bleibt noetig, damit Kollision und Physik ebenfalls dort stehen. */
        entity.setPosition(x, y, z);
        entity.physicsPosition.set(x, y, z);
        entity.physicsRotation.set(qx, qy, qz, qw);
        entity.renderRotation.set(qx, qy, qz, qw);
    }

    /**
     * Darf dieser Actor das Fahrzeug fuehren? Es darf immer nur einer.
     *
     * <p>Sassen zwei Actors im selben Auto, nagelte jeder es mit seiner eigenen
     * Aufnahme fest - der Beifahrer mit der Bahn aus seinem Aufnahmedurchgang, die
     * ein Stueck neben der des Fahrers liegt. Das Auto sprang jeden Tick zwischen
     * beiden hin und her. Jetzt faehrt nur, wer auf dem Fahrersitz sitzt. Ein
     * Beifahrer sitzt einfach auf seinem Platz, dort setzt DynamX ihn jeden Tick hin.
     * Ist der Fahrersitz leer, faehrt der erste Actor, bis er aussteigt.</p>
     */
    private static boolean steers(Entity actor, Entity vehicle, int side)
    {
        if (vehicle instanceof IModuleContainer.ISeatsContainer)
        {
            SeatsModule seats = ((IModuleContainer.ISeatsContainer) vehicle).getSeats();
            Entity driver = seats == null ? null : seats.getControllingPassenger();

            if (driver != null)
            {
                return driver == actor;
            }
        }

        /* Der Fahrer ist ausgestiegen und das Auto steht fest: ein Beifahrer uebernimmt
         * es nicht mit der Bahn aus seinem eigenen Aufnahmedurchgang - sonst sprang es
         * dorthin, sobald einer ausstieg. Weiter geht es erst mit einem Fahrer. */
        if (HELD[side].containsKey(vehicle.getUniqueID()))
        {
            return vehicle.getUniqueID().equals(HOLDER[side].get(actor.getUniqueID()));
        }

        for (Map.Entry<Entity, Entity> entry : DRIVEN[side].entrySet())
        {
            Entity other = entry.getKey();

            if (other != actor && entry.getValue() == vehicle && !other.isDead && other.getRidingEntity() == vehicle)
            {
                return false;
            }
        }

        return true;
    }

    /**
     * Abspielen alter Aufnahmen ohne Fahrzeug-Transform: Rotation aus Gier und Neigung
     * (dieselbe Formel wie DynamXGeometry.eulerToQuaternion, nur ohne Objekt-Pool).
     */
    public static void pinFromYawPitch(Entity actor, Entity vehicle, float x, float y, float z, float yaw, float pitch)
    {
        Quaternion rotation = new Quaternion().fromAngles((float) Math.toRadians(-pitch), (float) Math.toRadians(-yaw), 0F);

        pin(actor, vehicle, x, y, z, rotation.getX(), rotation.getY(), rotation.getZ(), rotation.getW());
    }

    /**
     * Abspielen, Actor sitzt in keinem Fahrzeug: Ist er gerade als Fahrer ausgestiegen,
     * bleibt das Auto genau an seiner letzten Pose stehen (kinematisch, ohne Schwung),
     * bis wieder ein Fahrer einsteigt. Jeden Tick neu festhalten - DynamX gibt einen
     * eingefrorenen Koerper nach einem Physik-Haenger von selbst frei
     * (EntityPhysicsState.UNFREEZE). Ein aussteigender Beifahrer aendert nichts.
     */
    public static void leave(Entity actor)
    {
        int side = side(actor);
        Entity vehicle = DRIVEN[side].remove(actor);

        if (vehicle != null)
        {
            float[] last = LAST[side].get(vehicle);

            if (!holdOnDriverExit || last == null || last.length < 7 || vehicle.isDead || !(vehicle instanceof PhysicsEntity))
            {
                unpin(vehicle);

                return;
            }

            BLEND[side].remove(vehicle);
            System.out.println(String.format(java.util.Locale.ROOT, "[Blockbuster] Fahrzeug %s festgehalten (%s) bei %.2f %.2f %.2f, Fahrzeug steht bei %.2f %.2f %.2f",
                vehicle.getUniqueID(), side == 0 ? "Server" : "Client", last[0], last[1], last[2], vehicle.posX, vehicle.posY, vehicle.posZ));
            HELD[side].put(vehicle.getUniqueID(), last.clone());
            HOLDER[side].put(actor.getUniqueID(), vehicle.getUniqueID());
            HELD_ENTITY[side].put(vehicle.getUniqueID(), vehicle);
        }

        UUID id = HOLDER[side].get(actor.getUniqueID());

        if (id == null)
        {
            return;
        }

        float[] pose = HELD[side].get(id);

        if (pose == null || !holdOnDriverExit)
        {
            HOLDER[side].remove(actor.getUniqueID());

            if (pose != null)
            {
                Entity cached = HELD_ENTITY[side].get(id);

                forget(side, id);

                if (cached != null && !cached.isDead)
                {
                    unpin(cached);
                }
            }

            return;
        }

        Entity holding = resolve(actor.world, side, id, pose);

        if (holding == null)
        {
            /* Gerade nicht geladen - Festhalten bleibt, bis es wieder auftaucht. */
            return;
        }

        PhysicsEntity<?> entity = (PhysicsEntity<?>) holding;

        if (side == 1 && followServerWhileHeld)
        {
            /* Client: der Server ist massgeblich. Hielt der Client eine leicht andere
             * Lage fest, schwebte das Auto, bis die Wiedergabe endete und DynamX die
             * Server-Lage uebernahm. */
            try
            {
                fr.dynamx.common.network.sync.variables.EntityPosVariable.EntityPositionData server = entity.synchronizedPosition.get();
                Vector3f sp = server == null ? null : server.getPosition();

                if (sp != null && sp.lengthSquared() > 0)
                {
                    float dx = sp.x - pose[0], dy = sp.y - pose[1], dz = sp.z - pose[2];
                    float d2 = dx * dx + dy * dy + dz * dz;

                    if (d2 > 0.0625F && d2 < 16F)
                    {
                        Quaternion sr = server.getRotation();

                        System.out.println(String.format(java.util.Locale.ROOT, "[Blockbuster] Fahrzeug %s: Client folgt Server-Lage (%.2f %.2f %.2f statt %.2f %.2f %.2f)",
                            id, sp.x, sp.y, sp.z, pose[0], pose[1], pose[2]));
                        pose[0] = sp.x;
                        pose[1] = sp.y;
                        pose[2] = sp.z;

                        if (sr != null)
                        {
                            pose[3] = sr.getX();
                            pose[4] = sr.getY();
                            pose[5] = sr.getZ();
                            pose[6] = sr.getW();
                        }
                    }
                }
            }
            catch (Throwable t)
            {
                warnOnce(t);
            }
        }

        apply(entity, new Vector3f(pose[0], pose[1], pose[2]), new Quaternion(pose[3], pose[4], pose[5], pose[6]), new Vector3f(), true);
        entity.physicsPosition.set(pose[0], pose[1], pose[2]);
        entity.physicsRotation.set(pose[3], pose[4], pose[5], pose[6]);
    }

    /**
     * Das festgehaltene Fahrzeug dieser UUID auf dieser Seite, auch wenn es inzwischen
     * als neues Objekt geladen wurde. Ein neues Objekt uebernimmt das Festhalten nur, wenn
     * es dort auftaucht, wo es festgehalten wurde - ein beim Szenenstart an der Startpose
     * neu gebautes Auto mit derselben UUID gehoert nicht mehr dazu.
     */
    private static Entity resolve(net.minecraft.world.World world, int side, UUID id, float[] pose)
    {
        Entity cached = HELD_ENTITY[side].get(id);

        if (cached != null && !cached.isDead && cached.world == world)
        {
            return cached;
        }

        HELD_ENTITY[side].remove(id);

        Entity found = null;

        if (world instanceof net.minecraft.world.WorldServer)
        {
            found = ((net.minecraft.world.WorldServer) world).getEntityFromUuid(id);
        }
        else if (world.getTotalWorldTime() % 5 == 0)
        {
            for (Entity entity : world.loadedEntityList)
            {
                if (entity instanceof PhysicsEntity && !entity.isDead && id.equals(entity.getUniqueID()))
                {
                    found = entity;

                    break;
                }
            }
        }

        if (!(found instanceof PhysicsEntity) || found.isDead)
        {
            return null;
        }

        double dx = found.posX - pose[0];
        double dy = found.posY - pose[1];
        double dz = found.posZ - pose[2];

        if (dx * dx + dy * dy + dz * dz > 9D)
        {
            forget(side, id);

            return null;
        }

        /* Frisch geladen: sofort an die Stelle, ohne Gleiten aus der Spawn-Position. */
        found.setPosition(pose[0], pose[1], pose[2]);
        found.prevPosX = found.lastTickPosX = pose[0];
        found.prevPosY = found.lastTickPosY = pose[1];
        found.prevPosZ = found.lastTickPosZ = pose[2];
        ((PhysicsEntity<?>) found).renderRotation.set(pose[3], pose[4], pose[5], pose[6]);
        ((PhysicsEntity<?>) found).prevRenderRotation.set(pose[3], pose[4], pose[5], pose[6]);
        LAST[side].put(found, pose.clone());
        HELD_ENTITY[side].put(id, found);

        return found;
    }

    private static void forget(int side, UUID id)
    {
        HELD[side].remove(id);
        HELD_ENTITY[side].remove(id);
        HOLDER[side].values().remove(id);
    }

    /**
     * Szenenstart: das Fahrzeug wird zurueckgesetzt, ein altes Festhalten gilt nicht mehr.
     */
    public static void forget(net.minecraft.world.World world, UUID id)
    {
        forget(world.isRemote ? 1 : 0, id);
    }

    /**
     * Der Actor faehrt nicht mehr: sein zuletzt gefuehrtes Fahrzeug freigeben.
     */
    public static void release(Entity actor)
    {
        Entity vehicle = DRIVEN[side(actor)].remove(actor);

        if (vehicle != null)
        {
            unpin(vehicle);
        }
    }

    /**
     * Fahrzeug wieder der Physik ueberlassen - sonst bleibt es fuer immer steif.
     */
    public static void unpin(Entity vehicle)
    {
        int side = side(vehicle);

        forget(side, vehicle.getUniqueID());
        BLEND[side].remove(vehicle);

        if (LAST[side].remove(vehicle) == null || !(vehicle instanceof PhysicsEntity))
        {
            return;
        }

        apply((PhysicsEntity<?>) vehicle, null, null, new Vector3f(), false);
    }

    /**
     * Tueren mitnehmen. MWRP-Schalter fix_bbtuermit.
     *
     * <p>DynamX haengt jede Tuer als eigenen Koerper per Gelenk an das Auto. Das Pinnen
     * versetzt aber nur das Auto - die Tuer-Koerper blieben am Startpunkt liegen. Zu sah
     * man das nicht (geschlossene Tueren zeichnet DynamX mit dem Auto), eine offene Tuer
     * hing aber am Einstiegspunkt fest. Und sobald das Auto wieder Physik bekam, riss das
     * Gelenk zur weit entfernten Tuer es durch die Luft.</p>
     */
    public static volatile boolean moveDoors = !Boolean.getBoolean("blockbuster.moveDoors.off");

    /** Im Physik-Thread: Tuer-Koerper um denselben Versatz wie das Auto bewegen. */
    private static void moveDoors(PhysicsEntity<?> entity, Vector3f oldPos, Quaternion oldRot, Vector3f newPos, Quaternion newRot, Vector3f velocity)
    {
        if (!(entity instanceof IModuleContainer.IDoorContainer) || !(entity instanceof fr.dynamx.common.entities.BaseVehicleEntity))
        {
            return;
        }

        fr.dynamx.common.entities.modules.DoorsModule doors = ((IModuleContainer.IDoorContainer) entity).getDoors();

        if (doors == null)
        {
            return;
        }

        fr.dynamx.common.contentpack.type.vehicle.ModularVehicleInfo info = ((fr.dynamx.common.entities.BaseVehicleEntity<?>) entity).getPackInfo();
        Quaternion inverse = oldRot.inverse();

        if (info == null || inverse == null)
        {
            return;
        }

        for (fr.dynamx.common.contentpack.parts.PartDoor part : info.getPartsByType(fr.dynamx.common.contentpack.parts.PartDoor.class))
        {
            fr.dynamx.common.entities.modules.DoorsModule.DoorPhysics door = doors.getDoorVarContainer(part.getId());
            com.jme3.bullet.objects.PhysicsRigidBody body = door == null ? null : door.getDoorBody();

            if (body == null)
            {
                continue;
            }

            Vector3f local = inverse.mult(body.getPhysicsLocation(new Vector3f()).subtractLocal(oldPos), new Vector3f());
            Quaternion localRot = inverse.mult(body.getPhysicsRotation(new Quaternion()));

            if (local.lengthSquared() > 16F)
            {
                /* Liegt schon weit weg (alter Stand): zurueck an den Platz am Auto, zu. */
                local = part.getCarAttachPoint().subtract(part.getDoorAttachPoint()).addLocal(info.getCenterOfMass());
                localRot = new Quaternion();
            }

            body.setPhysicsLocation(newRot.mult(local, new Vector3f()).addLocal(newPos));
            body.setPhysicsRotation(newRot.mult(localRot));
            body.setLinearVelocity(velocity);
            body.activate(true);
        }
    }

    public static boolean isPinned(Entity vehicle)
    {
        return vehicle != null && (LAST[side(vehicle)].containsKey(vehicle) || HELD[side(vehicle)].containsKey(vehicle.getUniqueID()));
    }

    private static void apply(final PhysicsEntity<?> entity, final Vector3f position, final Quaternion rotation, final Vector3f velocity, final boolean freeze)
    {
        Runnable task = new Runnable()
        {
            @Override
            public void run()
            {
                try
                {
                    AbstractEntityPhysicsHandler<?, ?> handler = entity.physicsHandler;

                    if (handler == null)
                    {
                        return;
                    }

                    com.jme3.bullet.collision.PhysicsCollisionObject chassis = handler.getCollisionObject();
                    Vector3f oldPos = position != null && rotation != null && chassis != null ? chassis.getPhysicsLocation(new Vector3f()) : null;
                    Quaternion oldRot = oldPos != null ? chassis.getPhysicsRotation(new Quaternion()) : null;

                    handler.setFreezePhysics(freeze);

                    if (position != null)
                    {
                        handler.setPhysicsPosition(position);
                    }

                    if (rotation != null)
                    {
                        handler.setPhysicsRotation(rotation);
                    }

                    handler.setLinearVelocity(velocity);
                    handler.setAngularVelocity(new Vector3f());

                    if (oldPos != null && moveDoors)
                    {
                        DynamXVehiclePin.moveDoors(entity, oldPos, oldRot, position, rotation, velocity);
                    }
                }
                catch (Throwable t)
                {
                    warnOnce(t);
                }
            }
        };

        if (entity.usesPhysicsWorld())
        {
            IPhysicsWorld world = DynamXContext.getPhysicsWorld(entity.world);

            if (world != null)
            {
                /* Vor dem naechsten Physikschritt, im Physik-Thread. Im Einzelspieler
                 * rechnet die Physik in einem eigenen Thread - direkt setzen wuerde mit
                 * dem Schritt kollidieren. */
                world.schedule(task);

                return;
            }
        }

        /* Keine Physikwelt auf dieser Seite (Server im Einzelspieler, Zuschauer-Client):
         * direkt die Felder setzen, aus denen DynamX Position und Darstellung liest. */
        if (position != null)
        {
            entity.physicsPosition.set(position);
        }

        if (rotation != null)
        {
            entity.physicsRotation.set(rotation);
        }
    }

    /**
     * Einmal pro Sitzung pruefen, ob die Formel fuer alte Aufnahmen stimmt: echte Rotation
     * gegen die aus Gier und Neigung rekonstruierte.
     */
    private static void checkConvention(PhysicsEntity<?> entity, Quaternion actual)
    {
        if (conventionChecked)
        {
            return;
        }

        conventionChecked = true;

        Quaternion rebuilt = new Quaternion().fromAngles((float) Math.toRadians(-entity.rotationPitch), (float) Math.toRadians(-entity.rotationYaw), 0F);

        System.out.println(String.format(java.util.Locale.ROOT,
            "[Blockbuster] Fahrzeug-Rotation echt=(%.3f %.3f %.3f %.3f) aus Gier/Neigung=(%.3f %.3f %.3f %.3f)",
            actual.getX(), actual.getY(), actual.getZ(), actual.getW(),
            rebuilt.getX(), rebuilt.getY(), rebuilt.getZ(), rebuilt.getW()));
    }

    private static void warnOnce(Throwable t)
    {
        if (!warned)
        {
            warned = true;
            System.out.println("[Blockbuster] Fahrzeug-Pin fehlgeschlagen: " + t);
        }
    }
}
