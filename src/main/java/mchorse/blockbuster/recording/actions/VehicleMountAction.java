package mchorse.blockbuster.recording.actions;

import io.netty.buffer.ByteBuf;
import mchorse.blockbuster.recording.data.Record;
import mchorse.blockbuster.recording.dynamx.DynamXCompat;
import mchorse.blockbuster.recording.dynamx.SceneVehicles;
import mchorse.blockbuster.utils.EntityUtils;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.network.ByteBufUtils;

import java.util.List;
import java.util.UUID;

/**
 * Specialized mount action for DynamX vehicles.
 *
 * Extends MountingAction to carry:
 * - seatIndex: which seat of a multi-seat vehicle the actor occupies
 * - startX/Y/Z + startYaw/Pitch: vehicle position at recording time, so
 *   playback can teleport the vehicle back to its starting pose on each
 *   replay / loop / stop.
 *
 * On apply() for isMounting=true:
 * 1. Teleports the target vehicle back to its recorded start position/rotation
 *    (so replay is repeatable even if the vehicle moved during a previous run)
 * 2. Calls BasePartSeat.mountEntity() via DynamXCompat so the SeatsModule
 *    receives the passenger mapping
 *
 * Falls back to vanilla startRiding()/dismount via super.apply() if the
 * target is not a DynamX vehicle (for forward-compat with older records).
 */
public class VehicleMountAction extends MountingAction
{
    public int seatIndex;
    public double startX;
    public double startY;
    public double startZ;
    public float startYaw;
    public float startPitch;
    public boolean hasStartPose;

    /**
     * Full NBT snapshot of the vehicle at recording-start time. Used to respawn
     * the vehicle if someone destroyed it between recording and playback.
     * Includes the entity "id" tag so EntityList.createEntityFromNBT can
     * reconstruct the correct vehicle subclass (Car, Boat, etc.).
     */
    public NBTTagCompound vehicleSnapshot;

    public VehicleMountAction()
    {
        super();
    }

    public VehicleMountAction(UUID target, boolean isMounting, int seatIndex)
    {
        super(target, isMounting);
        this.seatIndex = seatIndex;
    }

    public VehicleMountAction(UUID target, boolean isMounting, int seatIndex,
                              double startX, double startY, double startZ,
                              float startYaw, float startPitch,
                              NBTTagCompound vehicleSnapshot)
    {
        super(target, isMounting);
        this.seatIndex = seatIndex;
        this.startX = startX;
        this.startY = startY;
        this.startZ = startZ;
        this.startYaw = startYaw;
        this.startPitch = startPitch;
        this.hasStartPose = true;
        this.vehicleSnapshot = vehicleSnapshot;
    }

    @Override
    public void apply(EntityLivingBase actor)
    {
        if (!this.isMounting)
        {
            /* Dismount: do NOT teleport the vehicle here — the actor is still
             * riding it. Teleporting would snap the vehicle to the start pose
             * while the actor is still attached, leaving the actor floating
             * at the end-of-drive position. Vehicle reset happens at
             * playback stop via RecordPlayer.stopPlaying(). */
            super.apply(actor);
            return;
        }

        /* Ensure the vehicle exists — respawn from NBT snapshot if missing */
        Entity vehicle = this.ensureVehicle(actor.world);

        if (carriesRealPlayer(vehicle))
        {
            /* Ein echter Spieler sitzt noch drin - der wird herausgesetzt,
             * sonst sitzen zwei auf demselben Platz. */
            for (Entity passenger : new java.util.ArrayList<Entity>(vehicle.getPassengers()))
            {
                if (passenger instanceof net.minecraft.entity.player.EntityPlayerMP)
                {
                    passenger.dismountRidingEntity();
                    System.out.println("[Blockbuster] Fahrzeug " + this.target + ": Spieler " + passenger.getName() + " ausgestiegen, Actor uebernimmt");
                }
            }
        }

        if (DynamXCompat.isVehicle(vehicle))
        {
            /* Teleport vehicle to start pose only if playback tick == mount tick.
             * This is the FIRST mount of this playback loop — reset so each
             * loop starts from the same position.
             *
             * Nur wenn noch niemand drin sitzt und niemand es faehrt. Beim
             * Teleport werden alle Insassen herausgesetzt - stieg der Beifahrer
             * zu, flog der Fahrer-Actor aus dem Auto, lief neben/durch das Auto
             * weiter, und das Auto sprang an die Pose des Beifahrers. */
            if (this.hasStartPose && vehicle.getPassengers().isEmpty()
                    && !mchorse.blockbuster.recording.dynamx.DynamXVehiclePin.isPinned(vehicle))
            {
                this.teleportVehicle(vehicle);
            }

            boolean mounted = DynamXCompat.mountSeat(vehicle, actor, this.seatIndex);
            System.out.println("[Blockbuster] Fahrzeug " + this.target + ": Actor " + actor.getEntityId() + " eingestiegen=" + mounted + " (Fahrzeug-id=" + vehicle.getEntityId() + ")");

            if (mounted)
            {
                /* A fake player driving hands DynamX's physics authority to a
                 * client that does not exist, so the replayed controls never
                 * arrive and the car stays put with its engine running. Keep
                 * the simulation on the server for those.
                 *
                 * Deliberately NOT done for a real target player - they must
                 * keep authority on their own client or they lose control. */
                if (isFakePlayer(actor))
                {
                    DynamXCompat.forceServerSimulation(vehicle);
                }

                return;
            }
        }

        /* Fallback to vanilla mount if vehicle is not a DynamX entity */
        super.apply(actor);
    }

    /**
     * Find the vehicle by UUID, or respawn it from the NBT snapshot if the
     * original was destroyed. Returns null if no snapshot is available and
     * the vehicle cannot be found.
     */
    private Entity ensureVehicle(World world)
    {
        if (world.isRemote) return EntityUtils.entityByUUID(world, this.target);

        Entity vehicle = SceneVehicles.find(world, this.target, this.hasStartPose, this.startX, this.startZ);
        if (vehicle != null && !vehicle.isDead) return vehicle;

        /* Vehicle is missing or dead — try to respawn from snapshot */
        NBTTagCompound snapshot = this.vehicleSnapshot != null ? this.vehicleSnapshot : SNAPSHOTS.get(this.target);

        if (snapshot == null) return null;

        try
        {
            /* Clone snapshot so we don't mutate the persistent recording NBT */
            NBTTagCompound tag = snapshot.copy();

            stripOccupants(tag);

            /* Override stored position with start pose (in case snapshot was stale) */
            net.minecraft.nbt.NBTTagList posList = new net.minecraft.nbt.NBTTagList();
            posList.appendTag(new net.minecraft.nbt.NBTTagDouble(this.startX));
            posList.appendTag(new net.minecraft.nbt.NBTTagDouble(this.startY));
            posList.appendTag(new net.minecraft.nbt.NBTTagDouble(this.startZ));
            tag.setTag("Pos", posList);

            net.minecraft.nbt.NBTTagList rotList = new net.minecraft.nbt.NBTTagList();
            rotList.appendTag(new net.minecraft.nbt.NBTTagFloat(this.startYaw));
            rotList.appendTag(new net.minecraft.nbt.NBTTagFloat(this.startPitch));
            tag.setTag("Rotation", rotList);

            Entity spawned = EntityList.createEntityFromNBT(tag, world);
            if (spawned == null) return null;

            if (spawned.isDead)
            {
                System.out.println("[Blockbuster] Fahrzeug " + this.target + ": DynamX hat den Neuaufbau verworfen (Pack geaendert oder fehlt?)");
                return null;
            }

            /* Keep the original UUID so subsequent control actions find this entity */
            spawned.setUniqueId(this.target);
            spawned.setPositionAndRotation(this.startX, this.startY, this.startZ, this.startYaw, this.startPitch);
            SceneVehicles.stamp(spawned);

            /* Ein Spawn in einen ungeladenen Chunk scheitert still - beim Szenenstart
             * ist der Start-Chunk oft noch nicht da. */
            boolean chunkWasMissing = SceneVehicles.ensureChunk(world, this.startX, this.startZ);

            if (!world.spawnEntity(spawned))
            {
                Entity holder = world instanceof net.minecraft.world.WorldServer ? ((net.minecraft.world.WorldServer) world).getEntityFromUuid(this.target) : null;

                if (holder != null && !holder.isDead && DynamXCompat.isVehicle(holder))
                {
                    return holder;
                }

                String reason = holder != null ? "UUID noch belegt, altes Fahrzeug wurde in diesem Tick entfernt"
                    : chunkWasMissing ? "Chunk liess sich nicht laden" : "von einer Mod abgelehnt";

                System.out.println("[Blockbuster] Fahrzeug " + this.target + ": Spawn abgelehnt (" + reason + ")");
                return null;
            }

            SceneVehicles.adopt(spawned);
            return spawned;
        }
        catch (Throwable t)
        {
            System.out.println("[Blockbuster] Fahrzeug " + this.target + ": Neuaufbau fehlgeschlagen: " + t);
            return null;
        }
    }

    /**
     * Stellt ein frisches Fahrzeug an die aufgezeichnete Startpose.
     */
    private static void spawnAtStart(VehicleMountAction mount, World world)
    {
        Entity vehicle = mount.ensureVehicle(world);

        if (DynamXCompat.isVehicle(vehicle))
        {
            mount.teleportVehicle(vehicle);
            DynamXCompat.setVehicleControls(vehicle, 0);
            System.out.println("[Blockbuster] Fahrzeug " + mount.target + ": neu gespawnt (id=" + vehicle.getEntityId() + ")");
        }
        else
        {
            System.out.println("[Blockbuster] Fahrzeug " + mount.target + ": konnte nicht gespawnt werden");
        }
    }

    /**
     * Sitzt in diesem Fahrzeug ein echter Client-Spieler?
     *
     * <p>Ein Fake Player von Blockbuster ist zwar ein EntityPlayer, aber kein
     * EntityPlayerMP - der zaehlt hier bewusst nicht mit.</p>
     */
    private static boolean carriesRealPlayer(Entity vehicle)
    {
        if (vehicle == null || vehicle.isDead)
        {
            return false;
        }

        for (Entity passenger : vehicle.getPassengers())
        {
            if (passenger instanceof net.minecraft.entity.player.EntityPlayerMP)
            {
                return true;
            }
        }

        return false;
    }

    private void teleportVehicle(Entity vehicle)
    {
        if (vehicle == null) return;

        /* Remove any passengers first so they don't get stranded at the vehicle's
         * old position when we teleport (passenger positions only sync on the
         * vehicle's next onUpdate tick, which can leave them floating). */
        if (!vehicle.getPassengers().isEmpty())
        {
            vehicle.removePassengers();
        }

        vehicle.setLocationAndAngles(this.startX, this.startY, this.startZ, this.startYaw, this.startPitch);
        vehicle.prevPosX = vehicle.lastTickPosX = this.startX;
        vehicle.prevPosY = vehicle.lastTickPosY = this.startY;
        vehicle.prevPosZ = vehicle.lastTickPosZ = this.startZ;
        vehicle.prevRotationYaw = this.startYaw;
        vehicle.prevRotationPitch = this.startPitch;
        vehicle.motionX = 0;
        vehicle.motionY = 0;
        vehicle.motionZ = 0;
    }

    /**
     * Called when playback stops/starts/loops — scans the record for
     * VehicleMountActions and restores each vehicle:
     * - Teleports it back to its recorded start pose
     * - Respawns it from NBT snapshot if it was destroyed
     * - Stops the engine (controls=0) so it comes to rest
     */
    /** Wann welche Fahrzeug-UUID zuletzt zurueckgesetzt wurde (Welt-Tick). */
    private static final java.util.Map<java.util.UUID, Long> RESET_TICK = new java.util.HashMap<java.util.UUID, Long>();

    /** Letzter bekannter Snapshot je Fahrzeug-UUID, aus irgendeiner Aufnahme oder frisch vom Auto. */
    private static final java.util.Map<java.util.UUID, NBTTagCompound> SNAPSHOTS = new java.util.HashMap<java.util.UUID, NBTTagCompound>();

    public static NBTTagCompound knownSnapshot(UUID id)
    {
        return SNAPSHOTS.get(id);
    }

    /**
     * Sitzbelegung aus einem Snapshot entfernen.
     *
     * <p>DynamX traegt den Sitz ein, BEVOR das Einsteigen das EntityMountEvent
     * ausloest (BasePartSeat.mountEntity) - der Snapshot, den die Aufnahme dort
     * nimmt, enthaelt also "Seat&lt;id&gt;" mit der UUID des Aufnehmenden. Beim
     * Neuaufbau setzte SeatsModule.readFromNBT diesen Spieler wieder in den Sitz,
     * ohne dass er drin sass: DynamX zeichnete ihn dort als Klon mit.</p>
     */
    private static void stripOccupants(NBTTagCompound tag)
    {
        tag.removeTag("Passengers");

        for (String key : new java.util.ArrayList<String>(tag.getKeySet()))
        {
            if (key.matches("Seat\\d+") && tag.getTagId(key) == net.minecraftforge.common.util.Constants.NBT.TAG_STRING)
            {
                tag.removeTag(key);
            }
        }
    }

    private static NBTTagCompound snapshotOf(Entity vehicle)
    {
        try
        {
            NBTTagCompound tag = new NBTTagCompound();

            if (vehicle.writeToNBTOptional(tag))
            {
                stripOccupants(tag);

                return tag;
            }
        }
        catch (Throwable ignored) {}

        return null;
    }

    /**
     * Vor dem Loeschen eines Szenen-Fahrzeugs (/scene clear): Abbild sichern, damit das
     * naechste Abspielen es neu aufbauen kann. Auch in geladene Aufnahmen ohne Snapshot
     * (im Editor bearbeitet) eintragen - SNAPSHOTS ueberlebt keinen Neustart.
     *
     * @return false, wenn kein Abbild zu bekommen war - dann darf das Fahrzeug nicht weg
     */
    public static boolean preserveForRebuild(Entity vehicle)
    {
        UUID id = vehicle.getUniqueID();
        NBTTagCompound known = SNAPSHOTS.get(id);

        if (known == null)
        {
            known = snapshotOf(vehicle);
        }

        if (known == null)
        {
            return false;
        }

        SNAPSHOTS.put(id, known);

        for (Record record : mchorse.blockbuster.CommonProxy.manager.records.values())
        {
            if (record == null || record.actions == null) continue;

            for (List<Action> tickActions : record.actions)
            {
                if (tickActions == null) continue;

                for (Action action : tickActions)
                {
                    if (action instanceof VehicleMountAction)
                    {
                        VehicleMountAction mount = (VehicleMountAction) action;

                        if (id.equals(mount.target) && mount.isMounting && mount.hasStartPose && mount.vehicleSnapshot == null)
                        {
                            mount.vehicleSnapshot = known;
                            record.dirty = true;
                        }
                    }
                }
            }
        }

        return true;
    }

    public static void resetVehicles(Record record, World world)
    {
        if (record == null || world == null || world.isRemote) return;
        if (record.actions == null) return;

        for (List<Action> tickActions : record.actions)
        {
            if (tickActions == null) continue;

            for (Action action : tickActions)
            {
                if (!(action instanceof VehicleMountAction)) continue;
                VehicleMountAction mount = (VehicleMountAction) action;

                if (!mount.hasStartPose) continue;
                if (!mount.isMounting) continue; /* only first mount carries snapshot */

                /* Jeder Actor setzt beim Start seine eigenen Fahrzeuge zurueck. Nutzen
                 * zwei Aufnahmen dieselbe Fahrzeug-UUID, setzten beide im selben Tick
                 * dasselbe Auto zurueck - und es landete an der Startpose des
                 * anderen. Pro UUID und Tick nur einmal. Erst nach den Pruefungen
                 * oben markieren, sonst sperrte eine Aussteige-Aktion das Einsteigen. */
                long now = world.getTotalWorldTime();
                Long done = RESET_TICK.get(mount.target);

                if (done != null && done.longValue() == now) continue;

                RESET_TICK.put(mount.target, Long.valueOf(now));

                /* Altes Festhalten (Fahrer war ausgestiegen) gilt fuer die neue Runde nicht. */
                if (DynamXCompat.isAvailable())
                {
                    mchorse.blockbuster.recording.dynamx.DynamXVehiclePin.forget(world, mount.target);
                }

                if (mount.vehicleSnapshot != null)
                {
                    SNAPSHOTS.put(mount.target, mount.vehicleSnapshot);
                }

                Entity existing = SceneVehicles.find(world, mount.target, true, mount.startX, mount.startZ);

                if (existing == null || existing.isDead)
                {
                    /* Nichts zu ersetzen: sofort ein frisches an die Startpose. */
                    spawnAtStart(mount, world);

                    continue;
                }

                /* Insassen JETZT heraussetzen, solange das Fahrzeug noch da ist.
                 * DynamX meldet den Ausstieg per Sitz-Synchronisation an die
                 * Clients, und erst deren Verarbeitung schliesst das Fahrzeug-HUD
                 * (Tacho). Wer hier gleich loescht, dessen Zerstoer-Paket
                 * ueberholt die Meldung - der Tacho blieb dem Aufnehmenden dann
                 * dauerhaft in der Hand haengen. */
                for (Entity passenger : new java.util.ArrayList<Entity>(existing.getPassengers()))
                {
                    passenger.dismountRidingEntity();

                    if (passenger instanceof net.minecraft.entity.player.EntityPlayerMP)
                    {
                        System.out.println("[Blockbuster] Fahrzeug " + mount.target + ": Spieler " + passenger.getName() + " ausgestiegen");
                    }
                }

                /* Ohne Snapshot laesst sich das Auto nicht neu aufbauen - geloescht
                 * waere es dann fuer immer weg. Genau das passierte, sobald jemand
                 * die Aufnahme im Editor bearbeitet hatte: Aktionen gehen als
                 * Paket ohne Snapshot hin und her (toBuf), die bearbeitete Fassung
                 * hatte keinen mehr, und der naechste Start loeschte das Auto.
                 * Deshalb hier nachholen: aus einer anderen Aufnahme mit demselben
                 * Auto, sonst frisch vom Auto selbst - und in der Aufnahme sichern. */
                if (mount.vehicleSnapshot == null)
                {
                    NBTTagCompound known = SNAPSHOTS.get(mount.target);

                    if (known == null)
                    {
                        known = snapshotOf(existing);
                    }

                    if (known != null)
                    {
                        mount.vehicleSnapshot = known;
                        record.dirty = true;
                        SNAPSHOTS.put(mount.target, known);
                        System.out.println("[Blockbuster] Fahrzeug " + mount.target + ": Snapshot in Aufnahme " + record.filename + " wiederhergestellt");
                    }
                }

                if (mount.vehicleSnapshot == null)
                {
                    /* Letzter Ausweg: stehen lassen und nur zurueckstellen. */
                    if (DynamXCompat.isVehicle(existing))
                    {
                        mchorse.blockbuster.recording.dynamx.DynamXVehiclePin.unpin(existing);
                    }

                    mount.teleportVehicle(existing);
                    DynamXCompat.setVehicleControls(existing, 0);
                    System.out.println("[Blockbuster] Fahrzeug " + mount.target + ": kein Snapshot, nur zurueckgestellt statt neu gespawnt");

                    continue;
                }

                /* Loeschen und neu aufstellen erst im naechsten Tick, damit die
                 * Aussteige-Meldung vorher beim Client ankommt. Bis die Aufnahme
                 * einsteigt vergehen ohnehin Sekunden. */
                final Entity doomed = existing;
                final VehicleMountAction target = mount;
                net.minecraft.server.MinecraftServer server = world.getMinecraftServer();

                Runnable replace = new Runnable()
                {
                    @Override
                    public void run()
                    {
                        if (!doomed.isDead)
                        {
                            doomed.setDead();
                        }

                        /* Vollstaendig aus der Welt nehmen, sonst laegen gleich
                         * zwei mit derselben UUID drin und der Eintrag des neuen
                         * fiele beim Aufraeumen des alten mit weg. */
                        doomed.world.removeEntityDangerously(doomed);
                        System.out.println("[Blockbuster] Fahrzeug " + target.target + ": altes entfernt (id=" + doomed.getEntityId() + ")");

                        spawnAtStart(target, doomed.world);
                    }
                };

                if (server == null)
                {
                    replace.run();
                }
                else
                {
                    server.addScheduledTask(replace);
                }
            }
        }
    }

    /**
     * Ohne das bleibt das Fahrzeug beim Verschieben einer Aufnahme
     * (/record origin) an der alten Stelle stehen, waehrend der Actor
     * umzieht - startX/Y/Z und startYaw sind absolute Weltkoordinaten.
     */
    @Override
    public void changeOrigin(double rotation, double newX, double newY, double newZ, double firstX, double firstY, double firstZ)
    {
        if (!this.hasStartPose)
        {
            return;
        }

        double dx = this.startX - firstX;
        double dy = this.startY - firstY;
        double dz = this.startZ - firstZ;

        if (rotation != 0)
        {
            float cos = (float) Math.cos(rotation / 180 * Math.PI);
            float sin = (float) Math.sin(rotation / 180 * Math.PI);

            double xx = dx * cos - dz * sin;
            double zz = dx * sin + dz * cos;

            dx = xx;
            dz = zz;

            this.startYaw += rotation;
        }

        this.startX = newX + dx;
        this.startY = newY + dy;
        this.startZ = newZ + dz;
    }

    /**
     * Dasselbe fuer /record flip: gespiegelt wird die Position, und die
     * Gierung muss mitgespiegelt werden, sonst steht das Auto verkehrt herum.
     */
    @Override
    public void flip(String axis, double coordinate)
    {
        if (!this.hasStartPose)
        {
            return;
        }

        if (axis.equals("x"))
        {
            this.startX = coordinate + (coordinate - this.startX);
            this.startYaw = -this.startYaw;
        }
        else
        {
            this.startZ = coordinate + (coordinate - this.startZ);
            this.startYaw = 180F - this.startYaw;
        }
    }

    @Override
    public void fromBuf(ByteBuf buf)
    {
        super.fromBuf(buf);
        this.seatIndex = buf.readInt();
        this.hasStartPose = buf.readBoolean();
        if (this.hasStartPose)
        {
            this.startX = buf.readDouble();
            this.startY = buf.readDouble();
            this.startZ = buf.readDouble();
            this.startYaw = buf.readFloat();
            this.startPitch = buf.readFloat();
        }
        buf.readBoolean(); /* snapshot not sent over network */
    }

    @Override
    public void toBuf(ByteBuf buf)
    {
        super.toBuf(buf);
        buf.writeInt(this.seatIndex);
        buf.writeBoolean(this.hasStartPose);
        if (this.hasStartPose)
        {
            buf.writeDouble(this.startX);
            buf.writeDouble(this.startY);
            buf.writeDouble(this.startZ);
            buf.writeFloat(this.startYaw);
            buf.writeFloat(this.startPitch);
        }
        buf.writeBoolean(false); /* snapshot is disk-only; too large for network packets */
    }

    @Override
    public void fromNBT(NBTTagCompound tag)
    {
        super.fromNBT(tag);
        this.seatIndex = tag.getInteger("Seat");
        if (tag.hasKey("StartX"))
        {
            this.startX = tag.getDouble("StartX");
            this.startY = tag.getDouble("StartY");
            this.startZ = tag.getDouble("StartZ");
            this.startYaw = tag.getFloat("StartYaw");
            this.startPitch = tag.getFloat("StartPitch");
            this.hasStartPose = true;
        }
        if (tag.hasKey("Snapshot"))
        {
            this.vehicleSnapshot = tag.getCompoundTag("Snapshot");
        }
    }

    @Override
    public void toNBT(NBTTagCompound tag)
    {
        super.toNBT(tag);
        tag.setInteger("Seat", this.seatIndex);
        if (this.hasStartPose)
        {
            tag.setDouble("StartX", this.startX);
            tag.setDouble("StartY", this.startY);
            tag.setDouble("StartZ", this.startZ);
            tag.setFloat("StartYaw", this.startYaw);
            tag.setFloat("StartPitch", this.startPitch);
        }
        if (this.vehicleSnapshot != null)
        {
            tag.setTag("Snapshot", this.vehicleSnapshot);
        }
    }

    /**
     * Is this actor one of Blockbuster's fake players (as opposed to a real
     * player being replayed)?
     */
    private static boolean isFakePlayer(EntityLivingBase actor)
    {
        if (!(actor instanceof net.minecraft.entity.player.EntityPlayer)) return false;

        try
        {
            mchorse.blockbuster.capabilities.recording.IRecording recording =
                    mchorse.blockbuster.capabilities.recording.Recording.get((net.minecraft.entity.player.EntityPlayer) actor);

            return recording != null && recording.isFakePlayer();
        }
        catch (Throwable ignored) {}

        return false;
    }
}
