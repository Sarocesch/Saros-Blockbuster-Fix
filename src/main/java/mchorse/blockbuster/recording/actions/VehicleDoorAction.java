package mchorse.blockbuster.recording.actions;

import io.netty.buffer.ByteBuf;
import mchorse.blockbuster.recording.dynamx.DynamXCompat;
import mchorse.blockbuster.recording.dynamx.DynamXDoors;
import mchorse.blockbuster.utils.EntityUtils;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.nbt.NBTTagCompound;

import java.util.UUID;

/**
 * Eine DynamX-Tuer geht auf oder zu.
 *
 * <p>DynamX-Tueren laufen ueber ein eigenes Paket statt ueber einen Block-Klick, deshalb
 * landeten sie nie in der Aufnahme - ein Actor konnte keine Autotuer oeffnen. Gilt fuer
 * jedes Fahrzeug, nicht nur das, in dem der Actor sitzt (hintere Tuer von aussen).</p>
 */
public class VehicleDoorAction extends Action
{
    public UUID vehicle;
    public byte door;
    public boolean open;

    public VehicleDoorAction()
    {}

    public VehicleDoorAction(UUID vehicle, byte door, boolean open)
    {
        this.vehicle = vehicle;
        this.door = door;
        this.open = open;
    }

    @Override
    public void apply(EntityLivingBase actor)
    {
        if (actor == null || actor.world.isRemote || this.vehicle == null || !DynamXDoors.enabled || !DynamXCompat.isAvailable())
        {
            return;
        }

        Entity target = EntityUtils.entityByUUID(actor.world, this.vehicle);

        if (target != null && !target.isDead)
        {
            DynamXDoors.setOpen(target, this.door, this.open);
        }
    }

    @Override
    public void fromBuf(ByteBuf buf)
    {
        super.fromBuf(buf);
        this.vehicle = new UUID(buf.readLong(), buf.readLong());
        this.door = buf.readByte();
        this.open = buf.readBoolean();
    }

    @Override
    public void toBuf(ByteBuf buf)
    {
        super.toBuf(buf);
        UUID id = this.vehicle == null ? new UUID(0, 0) : this.vehicle;
        buf.writeLong(id.getMostSignificantBits());
        buf.writeLong(id.getLeastSignificantBits());
        buf.writeByte(this.door);
        buf.writeBoolean(this.open);
    }

    @Override
    public void fromNBT(NBTTagCompound tag)
    {
        this.vehicle = tag.hasUniqueId("Vehicle") ? tag.getUniqueId("Vehicle") : null;
        this.door = tag.getByte("Door");
        this.open = tag.getBoolean("Open");
    }

    @Override
    public void toNBT(NBTTagCompound tag)
    {
        if (this.vehicle != null)
        {
            tag.setUniqueId("Vehicle", this.vehicle);
        }

        tag.setByte("Door", this.door);
        tag.setBoolean("Open", this.open);
    }

    @Override
    public boolean isSafe()
    {
        return true;
    }
}
