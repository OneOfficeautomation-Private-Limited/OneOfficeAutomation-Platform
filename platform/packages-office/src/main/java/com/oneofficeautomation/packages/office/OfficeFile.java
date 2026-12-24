package com.oneofficeautomation.packages.office;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Says in plain words why a file did not open as a workbook, a document or a presentation, from what the file really is. */
final class OfficeFile {
    private OfficeFile() { }

    static final String WORKBOOK = "an Excel workbook", DOCUMENT = "a Word document", SLIDES = "a PowerPoint presentation";

    /** "Cannot open C:\x\a.pptx: it is an Excel workbook, not a PowerPoint presentation". */
    static String cannotOpen(String what, Path p, Throwable e, String wanted) { return "Cannot open " + what + p + ": " + why(p, e, wanted); }

    private static String why(Path p, Throwable e, String wanted) {
        if (e instanceof FileSystemException f) {
            if (e instanceof NoSuchFileException) return "it is not there";
            return e instanceof AccessDeniedException || f.getReason() == null ? "it may not be read" : "another program has it open";
        }
        try {
            if (Files.isDirectory(p)) return "it is a folder";
            if (Files.size(p) == 0) return "it is empty";
            String is = kind(p);
            if (is == null) return "it is not " + wanted + ", or it is damaged";
            if (!is.equals(wanted)) return "it is " + is + ", not " + wanted;
        } catch (IOException x) { return "it cannot be read"; }
        String m = e.getMessage();   // the right kind of file, with something else wrong
        return m == null || m.isBlank() || m.contains("Exception") || m.contains("http://") ? "it is damaged" : m;
    }

    /** What the file is by its content, or null when it is none of the three (an old .xls, .doc or .ppt counts as unknown). */
    private static String kind(Path p) throws IOException {
        try (InputStream in = Files.newInputStream(p); ZipInputStream z = new ZipInputStream(in)) {
            int n = 0;
            for (ZipEntry e; n++ < 2000 && (e = z.getNextEntry()) != null; ) {
                String name = e.getName();
                if (name.startsWith("xl/")) return WORKBOOK;
                if (name.startsWith("word/")) return DOCUMENT;
                if (name.startsWith("ppt/")) return SLIDES;
            }
            return null;
        } catch (IllegalArgumentException | java.util.zip.ZipException e) { return null; }
    }
}
