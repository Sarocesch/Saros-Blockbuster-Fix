package mchorse.blockbuster.network.common.scene;

import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PacketScenes implements IMessage
{
    public List<String> scenes = new ArrayList<String>();
    /** Szene -> Ordner im Szenen-Menue. */
    public Map<String, String> folders = new HashMap<String, String>();

    public PacketScenes()
    {}

    public PacketScenes(List<String> scenes)
    {
        this.scenes = scenes;
        this.folders = mchorse.blockbuster.recording.scene.SceneFolders.all();
    }

    @Override
    public void fromBytes(ByteBuf buf)
    {
        for (int i = 0, c = buf.readInt(); i < c; i ++)
        {
            this.scenes.add(ByteBufUtils.readUTF8String(buf));
        }

        for (int i = 0, c = buf.isReadable() ? buf.readInt() : 0; i < c; i ++)
        {
            this.folders.put(ByteBufUtils.readUTF8String(buf), ByteBufUtils.readUTF8String(buf));
        }
    }

    @Override
    public void toBytes(ByteBuf buf)
    {
        buf.writeInt(this.scenes.size());

        for (String scene : this.scenes)
        {
            ByteBufUtils.writeUTF8String(buf, scene);
        }

        buf.writeInt(this.folders.size());

        for (Map.Entry<String, String> entry : this.folders.entrySet())
        {
            ByteBufUtils.writeUTF8String(buf, entry.getKey());
            ByteBufUtils.writeUTF8String(buf, entry.getValue());
        }
    }
}