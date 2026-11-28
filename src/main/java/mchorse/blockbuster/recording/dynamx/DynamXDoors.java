package mchorse.blockbuster.recording.dynamx;

import fr.dynamx.api.entities.IModuleContainer;
import fr.dynamx.api.events.VehicleEntityEvent;
import fr.dynamx.common.contentpack.parts.PartDoor;
import fr.dynamx.common.entities.BaseVehicleEntity;
import fr.dynamx.common.entities.modules.DoorsModule;
import mchorse.blockbuster.CommonProxy;
import mchorse.blockbuster.recording.actions.Action;
import mchorse.blockbuster.recording.actions.VehicleDoorAction;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * DynamX-Tueren aufnehmen und abspielen. MWRP-Schalter fix_bbtueren.
 *
 * <p>Klickt ein aufnehmender Spieler ein Fahrzeug an (Tuer oder Sitz mit Tuer), wird
 * dieses Fahrzeug beobachtet. Jede Aenderung einer Tuer (auf/zu) landet als
 * {@link VehicleDoorAction} in der Aufnahme - auch das automatische Oeffnen und
 * Schliessen beim Einsteigen durch eine Tuer.</p>
 *
 * <p>Referenziert DynamX direkt. Nur registrieren bzw. aufrufen, wenn DynamX geladen ist.</p>
 */
public class DynamXDoors
{
    public static volatile boolean enabled = !Boolean.getBoolean("blockbuster.vehicleDoors.off");

    /** Aufnehmender Spieler -> beobachtete Fahrzeuge -> zuletzt gesehener Zustand je Tuer (true = offen). */
    private static final Map<UUID, Map<Entity, Map<Byte, Boolean>>> WATCHED = new HashMap<UUID, Map<Entity, Map<Byte, Boolean>>>();

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onInteract(VehicleEntityEvent.PlayerInteract event)
    {
        EntityPlayer player = event.getPlayer();

        if (!enabled || player == null || player.world.isRemote || CommonProxy.manager.getActions(player) == null)
        {
            return;
        }

        Entity vehicle = event.getEntity();
        Map<Entity, Map<Byte, Boolean>> vehicles = WATCHED.get(player.getUniqueID());

        if (vehicles == null)
        {
            vehicles = new WeakHashMap<Entity, Map<Byte, Boolean>>();
            WATCHED.put(player.getUniqueID(), vehicles);
        }

        if (!vehicles.containsKey(vehicle))
        {
            /* Stand VOR dem Klick merken - DynamX schaltet die Tuer erst nach dem Event. */
            vehicles.put(vehicle, states(vehicle));
        }
    }

    /**
     * Jeden Server-Tick fuer jeden aufnehmenden Spieler: geaenderte Tueren aufschreiben.
     */
    public static void tick(EntityPlayer player)
    {
        Map<Entity, Map<Byte, Boolean>> vehicles = WATCHED.get(player.getUniqueID());

        if (vehicles == null || vehicles.isEmpty())
        {
            return;
        }

        List<Action> events = CommonProxy.manager.getActions(player);

        if (events == null || !enabled)
        {
            WATCHED.remove(player.getUniqueID());

            return;
        }

        Iterator<Map.Entry<Entity, Map<Byte, Boolean>>> it = vehicles.entrySet().iterator();

        while (it.hasNext())
        {
            Map.Entry<Entity, Map<Byte, Boolean>> entry = it.next();
            Entity vehicle = entry.getKey();

            if (vehicle == null || vehicle.isDead)
            {
                it.remove();

                continue;
            }

            Map<Byte, Boolean> known = entry.getValue();

            for (Map.Entry<Byte, Boolean> now : states(vehicle).entrySet())
            {
                Boolean before = known.get(now.getKey());

                if (before == null || before.booleanValue() != now.getValue().booleanValue())
                {
                    known.put(now.getKey(), now.getValue());
                    events.add(new VehicleDoorAction(vehicle.getUniqueID(), now.getKey().byteValue(), now.getValue().booleanValue()));
                }
            }
        }
    }

    public static void clearPlayer(UUID player)
    {
        WATCHED.remove(player);
    }

    public static void clearAll()
    {
        WATCHED.clear();
    }

    /**
     * Abspielen: Tuer auf- bzw. zumachen. Laeuft auf dem Server, DynamX schickt den
     * Zustand an alle Clients.
     */
    public static void setOpen(Entity vehicle, byte doorId, boolean open)
    {
        DoorsModule doors = doors(vehicle);

        if (doors == null)
        {
            return;
        }

        PartDoor door = doors.getPartDoor(doorId);

        if (door == null)
        {
            return;
        }

        if (door.isEnabled() && !doors.isDoorAttached(doorId))
        {
            /* Abgefallene oder nie angesetzte Tuer: erst anbringen. */
            doors.spawnDoor(door);
        }

        DoorsModule.DoorState state = doors.getCurrentState(doorId);
        boolean isOpen = state == DoorsModule.DoorState.OPENING || state == DoorsModule.DoorState.OPENED;

        if (state != null && isOpen == open)
        {
            return;
        }

        doors.setDoorState(doorId, open ? DoorsModule.DoorState.OPENING : DoorsModule.DoorState.CLOSING);
    }

    /** Tuer-Zustaende eines Fahrzeugs; Tueren ohne bisherigen Zustand fehlen. */
    private static Map<Byte, Boolean> states(Entity vehicle)
    {
        Map<Byte, Boolean> out = new HashMap<Byte, Boolean>();
        DoorsModule doors = doors(vehicle);

        if (doors == null)
        {
            return out;
        }

        for (PartDoor door : ((BaseVehicleEntity<?>) vehicle).getPackInfo().getPartsByType(PartDoor.class))
        {
            DoorsModule.DoorState state = doors.getCurrentState(door.getId());

            if (state != null)
            {
                out.put(Byte.valueOf(door.getId()), Boolean.valueOf(state == DoorsModule.DoorState.OPENING || state == DoorsModule.DoorState.OPENED));
            }
        }

        return out;
    }

    private static DoorsModule doors(Entity vehicle)
    {
        if (!(vehicle instanceof BaseVehicleEntity) || !(vehicle instanceof IModuleContainer.IDoorContainer))
        {
            return null;
        }

        try
        {
            return ((IModuleContainer.IDoorContainer) vehicle).getDoors();
        }
        catch (Throwable t)
        {
            return null;
        }
    }
}
