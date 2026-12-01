package com.nguonpos.edge.update;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformInstallerTest {

    @Test
    void theWindowsUpdateClosesTheAppAndAlwaysBringsTheTillBack() {
        String script = PlatformInstaller.windowsScript(
                Path.of("C:/ProgramData/NguonPOS/edge/updates/nguon-pos_0.3.15_x64-setup.exe"),
                Path.of("C:/ProgramData/NguonPOS/edge/updates"), "0.3.15");
        List<String> lines = List.of(script.split("\r\n"));
        int kill = indexOf(lines, "taskkill /F /IM nguon-pos.exe");
        int install = indexOf(lines, "/wait");
        int service = indexOf(lines, "sc start NguonEdge");
        int app = indexOf(lines, "NguonPOS\\Launch");
        int result = indexOf(lines, "last-result");
        // Close the app, install (waiting for it), then — unconditionally — service and app back, result noted.
        assertTrue(kill < install && install < service && service < app && app < result, script);
        assertTrue(lines.get(install).endsWith("\" /S"), lines.get(install));
        assertTrue(lines.stream().noneMatch(l -> l.startsWith("if ") || l.contains("goto")), "no step may be skipped");
        assertEquals("@echo off", lines.getFirst());
    }

    private static int indexOf(List<String> lines, String part) {
        for (int i = 0; i < lines.size(); i++) if (lines.get(i).contains(part)) return i;
        throw new AssertionError("missing: " + part);
    }
}
