package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Presentation order only. The installer file list and the staged plan keep their original order. */
record UpdateRows(String file, String group, String title, long bytes) {
    static List<UpdateRows> downloads(List<Pack.Entry> files, ModChoices choices) {
        Map<Pack.Entry, OptionalMods.Item> byFile = new HashMap<>();
        for (var item : choices.catalog().items()) byFile.put(item.file(), item);
        var optional = new ArrayList<UpdateRows>();
        var dependencies = new ArrayList<UpdateRows>();
        var required = new ArrayList<UpdateRows>();
        for (var file : files) {
            var item = byFile.get(file);
            String title = ModIcons.displayName(file.name());
            if (item == null) {
                required.add(new UpdateRows(file.name(), "required", title, file.size()));
            } else {
                if (title.equals(file.name())) title = item.title();
                if (item.id().equals("searchables") && choices.selected().contains("controlling"))
                    dependencies.add(new UpdateRows(file.name(), "dependency", title, file.size()));
                else optional.add(new UpdateRows(file.name(), "optional", title, file.size()));
            }
        }
        optional.addAll(dependencies);
        optional.addAll(required);
        return optional;
    }

    static UpdateRows backup(Pack.Backup file) {
        return new UpdateRows(file.name(), "backup", file.name(), file.size());
    }

    List<String> metadata(Locale locale) {
        boolean ru = locale.getLanguage().equals("ru");
        String size = bytes < 1048576L
                ? Math.round(bytes / 1024d) + (ru ? " КБ" : " KB")
                : String.format(locale, "%.1f", bytes / 1048576d) + (ru ? " МБ" : " MB");
        return List.of(group, title, size);
    }
}
