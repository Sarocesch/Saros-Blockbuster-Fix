package mchorse.blockbuster.network.client;

import mchorse.blockbuster.network.common.structure.PacketStructure;
import mchorse.blockbuster_pack.morphs.StructureMorph;
import mchorse.blockbuster_pack.morphs.structure.StructureRenderer;
import mchorse.mclib.network.ClientMessageHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTUtil;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.Chunk;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.init.Biomes;
import net.minecraft.profiler.Profiler;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameType;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.structure.template.PlacementSettings;
import net.minecraft.world.gen.structure.template.Template;
import net.minecraft.world.storage.ISaveHandler;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

public class ClientHandlerStructure extends ClientMessageHandler<PacketStructure>
{
    @Override
    @SideOnly(Side.CLIENT)
    public void run(EntityPlayerSP player, PacketStructure message)
    {
        final long seq = SEQ.incrementAndGet();

        LATEST.put(message.name, seq);

        if (buildAsync && message.tag != null)
        {
            BUILDER.execute(() -> buildInBackground(message, seq));

            return;
        }

        this.runOnMainThread(message, seq);
    }

    /* Saro 05.12.: Struktur-Morphs bauten ihre Hilfswelt samt Licht im Hauptthread (Einmal-Ruckler, Profil
     * AcrNyVsLYg8IOUzewbu4Gw). Jetzt baut ein Nebenthread Hilfswelt, Chunks und alle Bloecke ohne Tile-Entity samt
     * Licht; der Hauptthread setzt nur noch Tile-Entity-Bloecke und Entities. MWRP-Schalter fix_bbstrukturasync. */
    public static volatile boolean buildAsync = !Boolean.getBoolean("blockbuster.structureAsync.off");

    private static final AtomicLong SEQ = new AtomicLong();
    private static final Map<String, Long> LATEST = new ConcurrentHashMap<String, Long>();
    private static final ExecutorService BUILDER = Executors.newSingleThreadExecutor((r) ->
    {
        Thread t = new Thread(r, "Blockbuster Structure Builder");

        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);

        return t;
    });

    @SideOnly(Side.CLIENT)
    private void buildInBackground(PacketStructure message, long seq)
    {
        Prepared prepared = null;

        try
        {
            prepared = prepare(message);
        }
        catch (Throwable e)
        {
            e.printStackTrace();
            prepared = null;
        }

        final Prepared result = prepared;

        Minecraft.getMinecraft().addScheduledTask(() ->
        {
            if (result == null)
            {
                /* Fehler im Nebenthread: alter Weg im Hauptthread */
                this.runOnMainThread(message, seq);

                return;
            }

            if (!isLatest(message.name, seq))
            {
                return;
            }

            StructureRenderer renderer;

            try
            {
                renderer = result.finish();
            }
            catch (Exception e)
            {
                e.printStackTrace();

                return;
            }

            StructureRenderer old = StructureMorph.STRUCTURES.remove(message.name);

            if (old != null)
            {
                old.delete();
            }

            StructureMorph.STRUCTURES.put(message.name, renderer);
        });
    }

    private static boolean isLatest(String name, long seq)
    {
        Long latest = LATEST.get(name);

        return latest == null || latest == seq;
    }

    /**
     * Nebenthread-Teil: Hilfswelt, Chunks und alle Bloecke ohne Tile-Entity samt Licht. Bloecke mit Tile-Entity
     * (z. B. LittleTiles) und Entities rufen fremden Mod-Code (Konstruktoren, readFromNBT, Events), der nicht fuer
     * Nebenthreads gedacht ist; die setzt {@link Prepared#finish()} danach im Hauptthread in dieselbe Welt.
     */
    @SideOnly(Side.CLIENT)
    private static Prepared prepare(PacketStructure message)
    {
        NBTTagCompound tag = message.tag;
        NBTTagList palette = tag.getTagList("palette", 10);
        boolean[] paletteTe = new boolean[palette.tagCount()];

        for (int i = 0; i < palette.tagCount(); i++)
        {
            IBlockState state = NBTUtil.readBlockState(palette.getCompoundTagAt(i));

            paletteTe[i] = state.getBlock().hasTileEntity(state);
        }

        NBTTagList blocks = tag.getTagList("blocks", 10);
        NBTTagList plain = new NBTTagList();
        NBTTagList rest = new NBTTagList();

        for (int i = 0; i < blocks.tagCount(); i++)
        {
            NBTTagCompound block = blocks.getCompoundTagAt(i);
            int index = block.getInteger("state");
            boolean te = block.hasKey("nbt") || index < 0 || index >= paletteTe.length || paletteTe[index];

            (te ? rest : plain).appendTag(block);
        }

        NBTTagCompound plainTag = tag.copy();
        NBTTagCompound restTag = null;

        plainTag.setTag("blocks", plain);
        plainTag.setTag("entities", new NBTTagList());

        if (!rest.hasNoTags() || !tag.getTagList("entities", 10).hasNoTags())
        {
            restTag = tag.copy();
            restTag.setTag("blocks", rest);
        }

        Profiler profiler = new Profiler();
        Template template = new Template();

        WorldSettings settings = new WorldSettings(0, GameType.CREATIVE, true, false, WorldType.DEFAULT);
        WorldInfo info = new WorldInfo(settings, message.name);
        WorldProvider provider = new WorldProviderSurface();
        FakeWorld world = new FakeWorld(null, info, provider, profiler, true, true);

        provider.setWorld(world);
        template.read(plainTag);
        loadChunks(world, template);
        template.addBlocksToWorld(world, ORIGIN, new PlacementSettings());

        return new Prepared(world, template.getSize(), restTag);
    }

    private static final BlockPos ORIGIN = new BlockPos(1, 1, 1);

    private static void loadChunks(FakeWorld world, Template template)
    {
        int w = template.getSize().getX();
        int d = template.getSize().getZ();

        for (int x = 0, cx = (w + 2) / 16 + 1; x < cx; x++)
        {
            for (int z = 0, cz = (d + 2) / 16 + 1; z < cz; z++)
            {
                ((ChunkProviderClient) world.getChunkProvider()).loadChunk(x, z);
            }
        }
    }

    @SideOnly(Side.CLIENT)
    private static class Prepared
    {
        private final FakeWorld world;
        private final BlockPos size;
        private final NBTTagCompound restTag;

        private Prepared(FakeWorld world, BlockPos size, NBTTagCompound restTag)
        {
            this.world = world;
            this.size = size;
            this.restTag = restTag;
        }

        /** Hauptthread: Tile-Entity-Bloecke und Entities wie bisher setzen, dann den Renderer anlegen. */
        private StructureRenderer finish()
        {
            this.world.background = false;

            if (this.restTag != null)
            {
                Template template = new Template();

                template.read(this.restTag);
                template.addBlocksToWorld(this.world, ORIGIN, new PlacementSettings());
            }

            return new StructureRenderer(this.size, this.world);
        }
    }

    @SideOnly(Side.CLIENT)
    private void runOnMainThread(PacketStructure message, long seq)
    {
        Minecraft.getMinecraft().addScheduledTask(() ->
        {
            try
            {
                /* Remove the structure if null was sent */
                if (message.tag == null)
                {
                    if (!isLatest(message.name, seq))
                    {
                        return;
                    }

                    StructureRenderer renderer = StructureMorph.STRUCTURES.get(message.name);

                    if (renderer != null)
                    {
                        renderer.delete();
                    }

                    return;
                }

                if (!isLatest(message.name, seq))
                {
                    return;
                }

                /* Finally clean the old one, if there was, and fill the structure */
                StructureRenderer renderer = createListFromTemplate(message);
                StructureRenderer old = StructureMorph.STRUCTURES.remove(message.name);

                if (old != null)
                {
                    old.delete();
                }

                StructureMorph.STRUCTURES.put(message.name, renderer);
            }
            catch (Exception e)
            {
                e.printStackTrace();
            }
        });
    }

    /**
     * This method creates a renderable display list which allows 
     * rendering fully baked into a display list.
     * 
     * This was harder than I thought...
     */
    @SideOnly(Side.CLIENT)
    private StructureRenderer createListFromTemplate(PacketStructure message)
    {
        Profiler profiler = new Profiler();
        Template template = new Template();
        PlacementSettings placement = new PlacementSettings();

        WorldSettings settings = new WorldSettings(0, GameType.CREATIVE, true, false, WorldType.DEFAULT);
        WorldInfo info = new WorldInfo(settings, message.name);
        WorldProvider provider = new WorldProviderSurface();
        FakeWorld world = new FakeWorld(null, info, provider, profiler, true);

        provider.setWorld(world);
        template.read(message.tag);

        BlockPos origin = new BlockPos(1, 1, 1);
        int w = template.getSize().getX();
        int d = template.getSize().getZ();

        for (int x = 0, cx = (w + 2) / 16 + 1; x < cx; x++)
        {
            for (int z = 0, cz = (d + 2) / 16 + 1; z < cz; z++)
            {
                ((ChunkProviderClient) world.getChunkProvider()).loadChunk(x, z);
            }
        }

        template.addBlocksToWorld(world, origin, placement);

        return new StructureRenderer(template.getSize(), world);
    }

    /**
     * Fake world class
     * 
     * Because the base world isn't enough to make this thing work
     */
    @SideOnly(Side.CLIENT)
    public static class FakeWorld extends World
    {
        public ChunkProviderClient clientChunkProvider;
        public Biome biome;

        /** Im Nebenthread gebaut: keine Nachbar-Updates, Licht direkt (ohne fremde Mixins); der Chunk-Speicher feuert keine Forge-Chunk-Events. */
        public boolean background;

        public FakeWorld(ISaveHandler saveHandlerIn, WorldInfo info, WorldProvider providerIn, Profiler profilerIn, boolean client)
        {
            this(saveHandlerIn, info, providerIn, profilerIn, client, false);
        }

        public FakeWorld(ISaveHandler saveHandlerIn, WorldInfo info, WorldProvider providerIn, Profiler profilerIn, boolean client, boolean background)
        {
            super(saveHandlerIn, info, providerIn, profilerIn, client);

            this.background = background;

            /* If not called, there would be NPE any time blocks accessed */
            this.chunkProvider = this.createChunkProvider();
            this.biome = Biomes.DEFAULT;
        }

        @Override
        protected boolean isChunkLoaded(int x, int z, boolean allowEmpty)
        {
            return allowEmpty || !this.getChunkProvider().provideChunk(x, z).isEmpty();
        }

        @Override
        protected IChunkProvider createChunkProvider()
        {
            if (this.clientChunkProvider == null)
            {
                this.clientChunkProvider = this.background ? new QuietChunkProvider(this) : new ChunkProviderClient(this);
            }

            return this.clientChunkProvider;
        }

        /**
         * This method fixes issues with lighting not being updated 
         * when structure template is being pasted into constructed 
         * world.
         */
        @Override
        public boolean isAreaLoaded(BlockPos center, int radius, boolean allowEmpty)
        {
            return true;
        }

        @Override
        public Biome getBiome(BlockPos pos)
        {
            return this.biome;
        }

        /**
         * Wie Forge World.setBlockState, aber im Nebenthread ohne die Mixins anderer Mods (z. B. MWRP
         * Mehrblock-Licht mit Hauptthread-Puffer). Licht wird wie bisher sofort geprueft.
         */
        @Override
        public boolean setBlockState(BlockPos pos, IBlockState newState, int flags)
        {
            if (!this.background)
            {
                return super.setBlockState(pos, newState, flags);
            }

            if (this.isOutsideBuildHeight(pos))
            {
                return false;
            }

            Chunk chunk = this.getChunkFromBlockCoords(pos);

            pos = pos.toImmutable();

            IBlockState oldState = this.getBlockState(pos);
            int oldLight = oldState.getLightValue(this, pos);
            int oldOpacity = oldState.getLightOpacity(this, pos);
            IBlockState previous = chunk.setBlockState(pos, newState);

            if (previous == null)
            {
                return false;
            }

            if (newState.getLightOpacity(this, pos) != oldOpacity || newState.getLightValue(this, pos) != oldLight)
            {
                this.checkLight(pos);
            }

            this.markAndNotifyBlock(pos, chunk, previous, newState, flags);

            return true;
        }

        @Override
        public void notifyNeighborsRespectDebug(BlockPos pos, net.minecraft.block.Block blockType, boolean updateObservers)
        {
            if (!this.background)
            {
                super.notifyNeighborsRespectDebug(pos, blockType, updateObservers);
            }
        }
    }

    /**
     * Chunk-Speicher der Hilfswelt im Nebenthread: wie ChunkProviderClient, aber ohne ChunkEvent.Load,
     * damit keine fremden Event-Handler ausserhalb des Hauptthreads laufen.
     */
    @SideOnly(Side.CLIENT)
    public static class QuietChunkProvider extends ChunkProviderClient
    {
        private final World fakeWorld;
        private final Map<Long, Chunk> chunks = new java.util.HashMap<Long, Chunk>();

        public QuietChunkProvider(World world)
        {
            super(world);

            this.fakeWorld = world;
        }

        @Override
        public Chunk loadChunk(int x, int z)
        {
            Chunk chunk = new Chunk(this.fakeWorld, x, z);

            this.chunks.put(ChunkPos.asLong(x, z), chunk);
            chunk.markLoaded(true);

            return chunk;
        }

        @Override
        public Chunk getLoadedChunk(int x, int z)
        {
            return this.chunks.get(ChunkPos.asLong(x, z));
        }

        @Override
        public Chunk provideChunk(int x, int z)
        {
            Chunk chunk = this.chunks.get(ChunkPos.asLong(x, z));

            return chunk == null ? super.provideChunk(x, z) : chunk;
        }

        @Override
        public void unloadChunk(int x, int z)
        {
            this.chunks.remove(ChunkPos.asLong(x, z));
        }

        @Override
        public boolean tick()
        {
            return false;
        }

        @Override
        public String makeString()
        {
            return "QuietChunkCache: " + this.chunks.size();
        }

        @Override
        public boolean isChunkGeneratedAt(int x, int z)
        {
            return this.chunks.containsKey(ChunkPos.asLong(x, z));
        }
    }
}