package mchorse.blockbuster.client.gui.dashboard.panels.scene;

import mchorse.blockbuster.CommonProxy;
import mchorse.blockbuster.network.Dispatcher;
import mchorse.blockbuster.network.common.scene.PacketRequestScenes;
import mchorse.blockbuster.network.common.scene.PacketSceneManage;
import mchorse.blockbuster.network.common.scene.PacketSceneRequestCast;
import mchorse.blockbuster.recording.scene.Scene;
import mchorse.blockbuster.recording.scene.SceneLocation;
import mchorse.blockbuster.recording.scene.SceneManager;
import mchorse.mclib.client.gui.framework.elements.GuiElement;
import mchorse.mclib.client.gui.framework.elements.buttons.GuiIconElement;
import mchorse.mclib.client.gui.framework.elements.buttons.GuiToggleElement;
import mchorse.mclib.client.gui.framework.elements.input.GuiTextElement;
import mchorse.mclib.client.gui.framework.elements.list.GuiStringListElement;
import mchorse.mclib.client.gui.framework.elements.modals.GuiConfirmModal;
import mchorse.mclib.client.gui.framework.elements.modals.GuiModal;
import mchorse.mclib.client.gui.framework.elements.modals.GuiPromptModal;
import mchorse.mclib.client.gui.framework.elements.utils.GuiContext;
import mchorse.mclib.client.gui.utils.Icons;
import mchorse.mclib.client.gui.utils.keys.IKey;
import mchorse.mclib.config.values.ValueBoolean;
import mchorse.mclib.utils.ColorUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.resources.I18n;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Scene manager GUI
 */
public class GuiSceneManager extends GuiElement
{
    public GuiScenePanel parent;
    public GuiStringListElement sceneList;

    /* Elements for scene manager */
    public GuiIconElement add;
    public GuiIconElement dupe;
    public GuiIconElement rename;
    public GuiIconElement remove;
    public GuiIconElement backup;
    public GuiIconElement folder;
    public GuiTextElement search;

    /** Alle Szenen ohne Ordnerzeilen (die Liste zeigt nur, was offen ist). */
    public final List<String> allScenes = new ArrayList<String>();
    private Map<String, String> folders = new HashMap<String, String>();
    private String current = "";

    /** Aufgeklappte Ordner, bleiben fuer die Sitzung. */
    private static final Set<String> OPEN = new HashSet<String>();
    private static final String FOLDER_ROW = "\u0001";

    public GuiSceneManager(Minecraft mc, GuiScenePanel parent)
    {
        super(mc);

        this.parent = parent;

        /* Scene manager elements */
        this.sceneList = new GuiStringListElement(mc, (scene) -> this.pick(scene.get(0)))
        {
            @Override
            protected boolean sortElements()
            {
                return false;
            }

            @Override
            protected String elementToString(String element)
            {
                if (element.startsWith(FOLDER_ROW))
                {
                    String name = element.substring(1);

                    return (OPEN.contains(name) ? "- " : "+ ") + name + " (" + GuiSceneManager.this.count(name) + ")";
                }

                return GuiSceneManager.this.isIndented(element) ? "   " + element : element;
            }

            @Override
            protected void drawElementPart(String element, int i, int x, int y, boolean hover, boolean selected)
            {
                if (element.startsWith(FOLDER_ROW))
                {
                    this.font.drawStringWithShadow(this.elementToString(element), x + 4, y + this.scroll.scrollItemSize / 2 - this.font.FONT_HEIGHT / 2, hover ? 0xFFFFA0 : 0xFFCC55);
                }
                else
                {
                    super.drawElementPart(element, i, x, y, hover, selected);
                }
            }
        };
        this.search = new GuiTextElement(mc, (text) -> this.rebuild());
        this.search.tooltip(IKey.str("Szenen suchen (Name oder Ordner)"));
        this.folder = new GuiIconElement(mc, Icons.FOLDER, (b) -> this.folderScene());
        this.folder.tooltip(IKey.str("Ordner fuer diese Szene festlegen"));
        this.add = new GuiIconElement(mc, Icons.ADD, (b) -> this.addScene());
        this.add.tooltip(IKey.lang("blockbuster.gui.scenes.add_scene"));
        this.dupe = new GuiIconElement(mc, Icons.DUPE, (b) -> this.dupeScene());
        this.dupe.tooltip(IKey.lang("blockbuster.gui.scenes.dupe_scene"));
        this.rename = new GuiIconElement(mc, Icons.EDIT, (b) -> this.renameScene());
        this.rename.tooltip(IKey.lang("blockbuster.gui.scenes.rename_scene"));
        this.remove = new GuiIconElement(mc, Icons.REMOVE, (b) -> this.removeScene());
        this.remove.tooltip(IKey.lang("blockbuster.gui.scenes.remove_scene"));
        this.backup = new GuiIconElement(mc, Icons.DOWNLOAD, (b) -> this.backupScene());
        this.backup.tooltip(IKey.str("Lokale Sicherung: Szene und alle ihre Aufnahmen auf deinen PC laden (.minecraft/blockbuster-sicherungen)"));

        this.search.flex().relative(this.area).set(2, 22, 0, 18).w(1, -4);
        this.sceneList.flex().relative(this.area).set(0, 42, 0, 0).w(1, 0).h(1, -42);
        this.folder.flex().relative(this.area).set(0, 2, 16, 16).x(1, -118);
        this.add.flex().relative(this.area).set(0, 2, 16, 16).x(1, -98);
        this.dupe.flex().relative(this.add.resizer()).set(20, 0, 16, 16);
        this.rename.flex().relative(this.dupe.resizer()).set(20, 0, 16, 16);
        this.remove.flex().relative(this.rename.resizer()).set(20, 0, 16, 16);
        this.backup.flex().relative(this.remove.resizer()).set(20, 0, 16, 16);

        /* Add children */
        this.add(this.search, this.sceneList, this.folder, this.add, this.dupe, this.rename, this.remove, this.backup);
        this.hideTooltip();
    }

    /* Ordner und Suche */

    private void pick(String row)
    {
        if (row.startsWith(FOLDER_ROW))
        {
            String name = row.substring(1);

            if (!OPEN.remove(name))
            {
                OPEN.add(name);
            }

            this.rebuild();

            return;
        }

        this.switchScene(row);
    }

    private int count(String folder)
    {
        int count = 0;

        for (String scene : this.allScenes)
        {
            if (folder.equals(this.folders.get(scene)))
            {
                count++;
            }
        }

        return count;
    }

    private boolean isIndented(String scene)
    {
        return this.folders.containsKey(scene) && this.search.field.getText().trim().isEmpty();
    }

    /** Liste neu aufbauen: Ordner (auf/zu), dann Szenen ohne Ordner. Bei Suche flach alle Treffer. */
    public void rebuild()
    {
        String filter = this.search.field.getText().trim().toLowerCase();
        List<String> sorted = new ArrayList<String>(this.allScenes);
        List<String> rows = new ArrayList<String>();

        Collections.sort(sorted);

        if (!filter.isEmpty())
        {
            for (String scene : sorted)
            {
                String folder = this.folders.get(scene);

                if (scene.toLowerCase().contains(filter) || (folder != null && folder.toLowerCase().contains(filter)))
                {
                    rows.add(scene);
                }
            }
        }
        else
        {
            Set<String> names = new TreeSet<String>();

            for (String scene : sorted)
            {
                if (this.folders.containsKey(scene))
                {
                    names.add(this.folders.get(scene));
                }
            }

            for (String name : names)
            {
                rows.add(FOLDER_ROW + name);

                if (OPEN.contains(name))
                {
                    for (String scene : sorted)
                    {
                        if (name.equals(this.folders.get(scene)))
                        {
                            rows.add(scene);
                        }
                    }
                }
            }

            for (String scene : sorted)
            {
                if (!this.folders.containsKey(scene))
                {
                    rows.add(scene);
                }
            }
        }

        this.sceneList.clear();
        this.sceneList.add(rows);
        this.sceneList.setCurrent(this.current);
    }

    private void folderScene()
    {
        if (!this.parent.getLocation().isScene())
        {
            return;
        }

        String name = this.parent.getLocation().getFilename();
        String old = this.folders.containsKey(name) ? this.folders.get(name) : "";

        GuiModal.addFullModal(this, () -> new GuiPromptModal(this.mc, IKey.str("Ordner fuer " + name + " - gleicher Name = gleicher Ordner, ein Minus = kein Ordner"), (value) ->
        {
            String folder = value.trim().equals("-") ? "" : value.trim().replace('=', '-');

            if (folder.isEmpty())
            {
                this.folders.remove(name);
            }
            else
            {
                this.folders.put(name, folder);
                OPEN.add(folder);
            }

            this.rebuild();
            Dispatcher.sendToServer(new PacketSceneManage(name, folder, PacketSceneManage.FOLDER));
        }).setValue(old));
    }

    /* Popup callbacks */

    private void switchScene(String scene)
    {
        this.parent.close();
        Dispatcher.sendToServer(new PacketSceneRequestCast(new SceneLocation(scene)));
    }

    private void addScene()
    {
        GuiModal.addFullModal(this, () -> new GuiPromptModal(this.mc, IKey.lang("blockbuster.gui.scenes.add_modal"), (name) ->
        {
            if (this.allScenes.contains(name) || !SceneManager.isValidFilename(name)) return;

            Scene scene = new Scene();

            scene.setId(name);
            this.allScenes.add(name);
            this.current = name;
            this.rebuild();

            this.parent.setScene(new SceneLocation(scene));
            this.parent.markUnsaved();
        }).filename());
    }

    private void dupeScene()
    {
        if (!this.parent.getLocation().isScene())
        {
            return;
        }

        GuiModal.addFullModal(this, () ->
        {

            GuiToggleElement dupeRecordings = new GuiToggleElement(this.mc, IKey.lang("blockbuster.gui.scenes.dupe_recordings"), null);

            GuiPromptModal modal = new GuiPromptModal(this.mc, IKey.lang("blockbuster.gui.scenes.dupe_modal"), (name) ->
            {
                if (this.allScenes.contains(name) || !SceneManager.isValidFilename(name)) return;

                /* Erst die eigenen Aenderungen speichern, dann kopiert der Server aus
                 * seiner Fassung. Man bleibt in der Original-Szene; die Kopie steht
                 * danach in der Liste. */
                this.parent.saveChanges();
                Dispatcher.sendToServer(new PacketSceneManage(this.parent.getLocation().getFilename(), name,
                    dupeRecordings.isToggled() ? PacketSceneManage.DUPE : PacketSceneManage.DUPE_SCENE));
            });

            dupeRecordings.tooltip(IKey.lang("blockbuster.gui.scenes.dupe_recordings_tooltip"));
            dupeRecordings.flex().relative(modal.bar).y(-50).x(10).w(1F, -20);
            dupeRecordings.toggled(true);
            modal.add(dupeRecordings);

            return modal.filename().setValue(this.parent.getLocation().getFilename());
        });
    }

    private void backupScene()
    {
        if (!this.parent.getLocation().isScene())
        {
            return;
        }

        this.parent.saveChanges();
        Dispatcher.sendToServer(new PacketSceneManage(this.parent.getLocation().getFilename(), "", PacketSceneManage.BACKUP));
    }

    private void renameScene()
    {
        if (!this.parent.getLocation().isScene())
        {
            return;
        }

        GuiModal.addFullModal(this, () ->
        {
            GuiPromptModal modal = new GuiPromptModal(mc, IKey.lang("blockbuster.gui.scenes.rename_modal"), (name) ->
            {
                if (this.allScenes.contains(name) || !SceneManager.isValidFilename(name)) return;

                String old = this.parent.getLocation().getFilename();
                String folder = this.folders.remove(old);

                if (folder != null)
                {
                    this.folders.put(name, folder);
                }

                this.allScenes.remove(old);
                this.parent.getLocation().getScene().setId(name);
                this.allScenes.add(name);
                this.current = name;
                this.rebuild();
                this.parent.setScene(new SceneLocation(this.parent.getLocation().getScene()));

                Dispatcher.sendToServer(new PacketSceneManage(old, name, PacketSceneManage.RENAME));
            });

            return modal.filename().setValue(this.parent.getLocation().getFilename());
        });
    }

    private void removeScene()
    {
        if (!this.parent.getLocation().isScene())
        {
            return;
        }

        GuiModal.addFullModal(this, () -> new GuiConfirmModal(this.mc, IKey.lang("blockbuster.gui.scenes.remove_modal"), (value) ->
        {
            if (!value) return;

            String name = this.parent.getLocation().getFilename();

            this.allScenes.remove(name);
            this.folders.remove(name);
            this.current = "";
            this.rebuild();
            this.sceneList.setCurrent((String) null);
            this.parent.setScene(new SceneLocation());

            Dispatcher.sendToServer(new PacketSceneManage(name, "", PacketSceneManage.REMOVE));
        }));
    }

    /* Scene manager methods */

    public void setScene(Scene scene)
    {
        this.current = scene == null ? "" : scene.getId();
        this.sceneList.setCurrent(this.current);
    }

    public void updateSceneList()
    {
        Dispatcher.sendToServer(new PacketRequestScenes());
    }

    public void add(List<String> scenes, Map<String, String> folders)
    {
        this.allScenes.clear();
        this.allScenes.addAll(scenes);
        this.folders = new HashMap<String, String>(folders);
        this.rebuild();
    }

    @Override
    public void draw(GuiContext context)
    {
        this.area.draw(0xaa000000);
        Gui.drawRect(this.area.x, this.area.y, this.area.ex(), this.area.y + 20, ColorUtils.HALF_BLACK);
        this.font.drawStringWithShadow(I18n.format("blockbuster.gui.scenes.title"), this.area.x + 6, this.area.y + 7, 0xffffff);

        super.draw(context);

        if (this.search.field.getText().isEmpty() && !this.search.isFocused())
        {
            this.font.drawStringWithShadow("Suchen...", this.search.area.x + 5, this.search.area.y + 5, 0x777777);
        }
    }
}