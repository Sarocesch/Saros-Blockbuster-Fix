package mchorse.blockbuster.recording.dynamx;

import mchorse.blockbuster.recording.actions.Action;
import mchorse.blockbuster.recording.actions.MountingAction;
import mchorse.blockbuster.recording.actions.VehicleDoorAction;
import mchorse.blockbuster.recording.actions.VehicleMountAction;
import mchorse.blockbuster.recording.data.Record;
import net.minecraft.nbt.NBTTagCompound;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Eine Aufnahme bindet ihr Auto per UUID (VehicleMountAction.target). Beim Kopieren
 * einer Szene wurden die Aufnahme-Dateien byte-genau kopiert - die Kopie hatte dieselbe
 * UUID, setzte beim Start das Auto der Original-Szene zurueck und fuhr es. Hier bekommt
 * jedes Auto der Kopie eine neue UUID; die Kopie baut sich ihr eigenes Auto aus dem
 * Snapshot an der Startpose.
 */
public class SceneVehicleRebind
{
    /** MWRP fix_bbkopieauto: kopierte Szene bekommt eigene Autos. */
    public static volatile boolean rebindOnCopy = !Boolean.getBoolean("blockbuster.rebindOnCopy.off");

    /**
     * Neue UUIDs fuer alle Autos dieser Aufnahmen. Dieselbe alte UUID bekommt in allen
     * Aufnahmen dieselbe neue (Fahrer und Beifahrer bleiben im selben Auto). Autos ohne
     * Snapshot behalten ihre UUID - ohne Snapshot liesse sich kein eigenes bauen.
     *
     * @return Anzahl der Autos mit neuer UUID
     */
    public static int rebind(List<Record> records, Map<UUID, UUID> map)
    {
        Set<UUID> buildable = new HashSet<UUID>();

        for (Record record : records)
        {
            for (VehicleMountAction mount : mounts(record))
            {
                if (mount.vehicleSnapshot != null || VehicleMountAction.knownSnapshot(mount.target) != null)
                {
                    buildable.add(mount.target);
                }
            }
        }

        for (UUID id : buildable)
        {
            if (!map.containsKey(id))
            {
                map.put(id, UUID.randomUUID());
            }
        }

        for (Record record : records)
        {
            boolean changed = false;

            for (List<Action> tick : record.actions)
            {
                if (tick == null)
                {
                    continue;
                }

                for (Action action : tick)
                {
                    if (action instanceof VehicleMountAction)
                    {
                        VehicleMountAction mount = (VehicleMountAction) action;
                        UUID now = map.get(mount.target);

                        if (now == null)
                        {
                            continue;
                        }

                        if (mount.isMounting && mount.vehicleSnapshot == null)
                        {
                            NBTTagCompound known = VehicleMountAction.knownSnapshot(mount.target);

                            if (known != null)
                            {
                                mount.vehicleSnapshot = known.copy();
                            }
                        }

                        mount.target = now;
                        changed = true;
                    }
                    else if (action instanceof VehicleDoorAction)
                    {
                        VehicleDoorAction door = (VehicleDoorAction) action;
                        UUID now = door.vehicle == null ? null : map.get(door.vehicle);

                        if (now != null)
                        {
                            door.vehicle = now;
                            changed = true;
                        }
                    }
                }
            }

            if (changed)
            {
                record.dirty = true;
            }
        }

        for (Map.Entry<UUID, UUID> entry : map.entrySet())
        {
            System.out.println("[Blockbuster] Szenen-Kopie: Auto " + entry.getKey() + " -> eigenes Auto " + entry.getValue());
        }

        return buildable.size();
    }

    /** Alle Autos (UUIDs), die diese Aufnahme faehrt, in Reihenfolge des ersten Einsteigens. */
    public static List<UUID> vehicles(Record record)
    {
        List<UUID> ids = new ArrayList<UUID>();

        for (VehicleMountAction mount : mounts(record))
        {
            if (!ids.contains(mount.target))
            {
                ids.add(mount.target);
            }
        }

        return ids;
    }

    private static List<VehicleMountAction> mounts(Record record)
    {
        List<VehicleMountAction> list = new ArrayList<VehicleMountAction>();

        if (record == null || record.actions == null)
        {
            return list;
        }

        for (List<Action> tick : record.actions)
        {
            if (tick == null)
            {
                continue;
            }

            for (Action action : tick)
            {
                if (action instanceof VehicleMountAction && ((VehicleMountAction) action).target != null
                    && !MountingAction.DEFAULT.equals(((VehicleMountAction) action).target))
                {
                    list.add((VehicleMountAction) action);
                }
            }
        }

        return list;
    }
}
