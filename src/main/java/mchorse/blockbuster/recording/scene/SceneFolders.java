package mchorse.blockbuster.recording.scene;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ordner im Szenen-Menue: welche Szene in welchem Ordner liegt. Eigene Datei neben
 * den Loop-Einstellungen, die Szenen selbst bleiben unveraendert. Jedes Mal frisch
 * gelesen - die Datei ist klein und so passt sie auch nach einem Weltwechsel.
 */
public class SceneFolders
{
    public static Map<String, String> all()
    {
        Map<String, String> map = new TreeMap<String, String>();
        File file = file();

        try
        {
            if (file != null && file.isFile())
            {
                for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8))
                {
                    int split = line.lastIndexOf('=');

                    if (split > 0 && split < line.length() - 1)
                    {
                        map.put(line.substring(0, split).trim(), line.substring(split + 1).trim());
                    }
                }
            }
        }
        catch (Throwable t)
        {
            System.out.println("[Blockbuster] " + file + " nicht lesbar: " + t);
        }

        return map;
    }

    /** Leerer Ordner = aus dem Ordner nehmen. */
    public static void set(String scene, String folder)
    {
        Map<String, String> map = all();
        folder = folder == null || folder.trim().equals("-") ? "" : folder.replace('=', '-').trim();

        if (folder.isEmpty())
        {
            map.remove(scene);
        }
        else
        {
            map.put(scene, folder);
        }

        write(map);
    }

    public static void rename(String from, String to)
    {
        Map<String, String> map = all();
        String folder = map.remove(from);

        if (folder != null)
        {
            map.put(to, folder);
            write(map);
        }
    }

    public static void copy(String from, String to)
    {
        String folder = all().get(from);

        if (folder != null)
        {
            set(to, folder);
        }
    }

    public static void remove(String scene)
    {
        set(scene, "");
    }

    private static void write(Map<String, String> map)
    {
        File file = file();

        try
        {
            if (file == null)
            {
                return;
            }

            List<String> lines = new ArrayList<String>();

            for (Map.Entry<String, String> entry : map.entrySet())
            {
                lines.add(entry.getKey() + "=" + entry.getValue());
            }

            file.getParentFile().mkdirs();
            Files.write(file.toPath(), lines, StandardCharsets.UTF_8);
        }
        catch (Throwable t)
        {
            System.out.println("[Blockbuster] " + file + " nicht schreibbar: " + t);
        }
    }

    private static File file()
    {
        File scenes = SceneManager.sceneFile("x");

        return scenes == null ? null : new File(scenes.getParentFile().getParentFile(), "szenen_ordner.txt");
    }
}
