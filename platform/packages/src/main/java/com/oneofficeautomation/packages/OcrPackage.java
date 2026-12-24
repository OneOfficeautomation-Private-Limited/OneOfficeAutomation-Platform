package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.*;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.event.InputEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.List;

/**
 * Optical character recognition with Tesseract when it is installed (open source, e.g. the UB Mannheim build on Windows), and
 * otherwise with the OCR engine built into Windows 10 and 11, so OCR works on a fresh runner without installing anything.
 * Reads text from images, image URLs, PDFs rendered to images, or the live screen, and can locate and click words, which is how
 * Citrix and legacy applications without accessible controls are automated.
 */
@OoaPackage(id = "ooa.ocr", name = "OCR", version = "1.0.0", description = "Read text from images, image URLs or the screen, and find or click text on the screen (Tesseract, or the OCR built into Windows when Tesseract is not installed).")
public final class OcrPackage {

    record Word(String text, int left, int top, int width, int height, int line, double conf) {}

    static String exe() {
        String env = System.getenv("OOA_TESSERACT");
        if (env != null && !env.isBlank()) return env;
        if (ProcessRunner.WINDOWS) for (String p : List.of("C:\\Program Files\\Tesseract-OCR\\tesseract.exe", "C:\\Program Files (x86)\\Tesseract-OCR\\tesseract.exe"))
            if (Files.isRegularFile(Path.of(p))) return p;
        return "tesseract";
    }

    static void checkLanguage(String lang) {
        if (lang == null || !lang.matches("^[a-z_+]{3,40}$")) throw new ActionException("OCR.BAD_LANGUAGE", "Invalid language '" + lang + "'", "Examples: eng, deu, eng+fra.");
    }

    /** auto (Tesseract when installed, else the OCR built into Windows), tesseract or windows; set with OOA_OCR_ENGINE. */
    static String engine() {
        String e = System.getenv("OOA_OCR_ENGINE");
        return e == null || e.isBlank() ? "auto" : e.strip().toLowerCase(Locale.ROOT);
    }

    /** Whether the file begins like a picture. Tesseract takes any other file for a list of pictures and prints its text back. */
    static boolean looksLikePicture(Path p) {
        byte[] b;
        try (var in = Files.newInputStream(p)) { b = in.readNBytes(12); } catch (IOException e) { return false; }
        String s = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
        return s.startsWith("\u0089PNG") || s.startsWith("\u00ff\u00d8") || s.startsWith("GIF8") || s.startsWith("BM") || s.startsWith("II*\0") || s.startsWith("MM\0*")
                || s.startsWith("RIFF") && s.endsWith("WEBP") || s.matches("(?s)P[1-7]\\s.*") || s.startsWith("\0\0\0\fjP");
    }

    private static ProcessRunner.Result tess(ActionContext ctx, Path image, String lang, int psm, boolean tsv, boolean enlarged) {
        checkLanguage(lang);
        if (engine().equals("windows")) return WindowsOcr.run(ctx, image, lang, tsv, enlarged);
        List<String> cmd = new ArrayList<>(List.of(exe(), image.toString(), "stdout", "-l", lang, "--psm", String.valueOf(psm)));
        if (tsv) cmd.add("tsv");
        ProcessRunner.Result r;
        try { r = ProcessRunner.run(ctx, cmd, null, null, 300); }
        catch (ActionException e) {
            if (!"PROCESS.NOT_FOUND".equals(e.code())) throw e;
            // a fresh runner has no Tesseract: Windows 10 and 11 include an OCR engine, used without any installation
            if (ProcessRunner.WINDOWS && !engine().equals("tesseract")) {
                ProcessRunner.Result w = WindowsOcr.run(ctx, image, lang, tsv, enlarged);
                WindowsOcr.noteOnce(ctx);
                return w;
            }
            throw new ActionException("OCR.NOT_INSTALLED", "No OCR engine on this runner: Tesseract is not installed" + (ProcessRunner.WINDOWS ? "" : " (the Windows OCR engine needs Windows 10 or later)"),
                    "Install Tesseract (on Windows the UB Mannheim installer, on Linux the tesseract-ocr package) or set OOA_TESSERACT to its program.");
        }
        if (r.exitCode() != 0) {
            if (r.stderr().contains("Failed loading language")) throw new ActionException("OCR.LANGUAGE_MISSING", "Tesseract language data '" + lang + "' is not installed", "Install the language pack for Tesseract.");
            if (!looksLikePicture(image)) throw new ActionException("OCR.UNSUPPORTED_IMAGE", "Not a readable image: " + image, "Use PNG, JPG, BMP, GIF, TIFF or WebP; read a PDF with the PDF commands.");
            throw new ActionException("OCR.FAILED", "Tesseract failed: " + ApplicationPackage.tail(r.stderr()), "Check the image is readable.");
        }
        return r;
    }

    static List<Word> words(String tsv) {
        List<Word> out = new ArrayList<>();
        for (String line : tsv.split("\\r?\\n")) {
            String[] c = line.split("\t", -1);
            if (c.length < 12 || !c[0].equals("5") || c[11].isBlank()) continue;
            try {
                int lineKey = Integer.parseInt(c[2]) * 1_000_000 + Integer.parseInt(c[3]) * 1000 + Integer.parseInt(c[4]);
                out.add(new Word(c[11], Integer.parseInt(c[6]), Integer.parseInt(c[7]), Integer.parseInt(c[8]), Integer.parseInt(c[9]), lineKey, Double.parseDouble(c[10])));
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    /** Finds a phrase as consecutive words on one line (case-insensitive); returns the bounding box or null. */
    static int[] locate(List<Word> ws, String phrase) { return locate(ws, phrase, 1); }

    /** The n-th (1-based) place a phrase appears, in reading order; null when it appears fewer times. */
    static int[] locate(List<Word> ws, String phrase, int occurrence) {
        List<int[]> all = locateAll(ws, phrase);
        return occurrence >= 1 && occurrence <= all.size() ? all.get(occurrence - 1) : null;
    }

    /** Every place a phrase appears as consecutive words on one line (case-insensitive), as {left, top, width, height}. */
    static List<int[]> locateAll(List<Word> ws, String phrase) {
        String[] target = phrase.trim().toLowerCase(Locale.ROOT).split("\\s+");
        List<int[]> out = new ArrayList<>();
        for (int i = 0; i + target.length <= ws.size(); i++) {
            boolean ok = true;
            for (int k = 0; k < target.length && ok; k++) {
                Word w = ws.get(i + k);
                String t = w.text().toLowerCase(Locale.ROOT).replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$", "");
                ok = w.line() == ws.get(i).line() && (k == target.length - 1 ? t.startsWith(target[k].replaceAll("[^\\p{L}\\p{N}]", "")) : t.equals(target[k].replaceAll("[^\\p{L}\\p{N}]", "")));
            }
            if (ok) {
                int l = Integer.MAX_VALUE, t = Integer.MAX_VALUE, r = 0, b = 0;
                for (int k = 0; k < target.length; k++) { Word w = ws.get(i + k); l = Math.min(l, w.left()); t = Math.min(t, w.top()); r = Math.max(r, w.left() + w.width()); b = Math.max(b, w.top() + w.height()); }
                out.add(new int[]{l, t, r - l, b - t});
            }
        }
        return out;
    }

    /**
     * Keeps the text between two markers and trims it: after a non-empty "after" marker (first occurrence) and before a
     * non-empty "before" marker (first occurrence after that); empty when a marker is missing.
     */
    public static String filterText(String text, String after, String before, boolean trim) {
        String t = text == null ? "" : text;
        if (after != null && !after.isEmpty()) {
            int i = t.indexOf(after);
            t = i < 0 ? "" : t.substring(i + after.length());
        }
        if (before != null && !before.isEmpty()) {
            int i = t.indexOf(before);
            t = i < 0 ? "" : t.substring(0, i);
        }
        return trim ? t.strip() : t;
    }

    /** Crops (when a region is given), scales up and optionally turns the image grey or black and white before OCR. */
    static final double MAX_OCR_PIXELS = 25_000_000;

    static BufferedImage prepare(BufferedImage img, Integer x, Integer y, Integer w, Integer h, double scale, String mode) {
        BufferedImage src = img;
        if (x != null || y != null || w != null || h != null) {
            if (x == null || y == null || w == null || h == null || w <= 0 || h <= 0)
                throw new ActionException("OCR.BAD_REGION", "A region needs x, y, width and height, with width and height above 0", "Set all four, or none for the whole image.");
            Rectangle r = new Rectangle(x, y, w, h).intersection(new Rectangle(0, 0, img.getWidth(), img.getHeight()));
            if (r.isEmpty()) throw new ActionException("OCR.BAD_REGION", "The region lies outside the image (" + img.getWidth() + "x" + img.getHeight() + ")", "Check the coordinates.");
            src = img.getSubimage(r.x, r.y, r.width, r.height);
        }
        if (scale < 1 || scale > 5) throw new ActionException("OCR.BAD_SCALE", "Scale must be between 1 and 5", "Use 2 or 3 for small text.");
        String m = mode == null ? "none" : mode.toLowerCase(Locale.ROOT);
        int type = switch (m) {
            case "none" -> BufferedImage.TYPE_INT_RGB;
            case "gray", "grey" -> BufferedImage.TYPE_BYTE_GRAY;
            case "black_white" -> BufferedImage.TYPE_BYTE_BINARY;
            default -> throw new ActionException("OCR.BAD_MODE", "Image mode must be none, gray or black_white", "Use none, gray or black_white.");
        };
        // a whole multi-monitor screen scaled up can need more memory than the runner has: keep the enlarged image
        // at about 25 megapixels, which is still far more detail than OCR needs
        double pixels = (double) src.getWidth() * src.getHeight();
        if (pixels * scale * scale > MAX_OCR_PIXELS) scale = Math.max(1, Math.sqrt(MAX_OCR_PIXELS / pixels));
        int nw = (int) Math.round(src.getWidth() * scale), nh = (int) Math.round(src.getHeight() * scale);
        BufferedImage out = new BufferedImage(nw, nh, type == BufferedImage.TYPE_BYTE_BINARY ? BufferedImage.TYPE_BYTE_GRAY : type);
        Graphics2D g = out.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, nw, nh);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(src, 0, 0, nw, nh, null);
        g.dispose();
        if (type == BufferedImage.TYPE_BYTE_BINARY) {  // threshold at the mean brightness
            long sum = 0;
            var raster = out.getRaster();
            for (int yy = 0; yy < nh; yy++) for (int xx = 0; xx < nw; xx++) sum += raster.getSample(xx, yy, 0);
            int thr = (int) (sum / Math.max(1, (long) nw * nh));
            BufferedImage bw = new BufferedImage(nw, nh, BufferedImage.TYPE_BYTE_BINARY);
            for (int yy = 0; yy < nh; yy++) for (int xx = 0; xx < nw; xx++) bw.setRGB(xx, yy, raster.getSample(xx, yy, 0) >= thr ? 0xFFFFFF : 0);
            out = bw;
        }
        return out;
    }

    private static Path temp(BufferedImage img) {
        try { Path p = Files.createTempFile("ooa-ocr-", ".png"); ImageIO.write(img, "png", p.toFile()); return p; }
        catch (IOException e) { throw new ActionException("FILE.IO_ERROR", e.getMessage(), "Check that the file or folder exists, is not open in another program, and that the runner's account may read and write it.", true); }
    }

    private static BufferedImage capture(Integer x, Integer y, Integer w, Integer h) {
        Robot robot = DesktopSupport.robot();
        Rectangle area = x == null || y == null || w == null || h == null ? new Rectangle(Toolkit.getDefaultToolkit().getScreenSize()) : new Rectangle(x, y, w, h);
        return robot.createScreenCapture(area);
    }

    private static Path capture(ActionContext ctx, Integer x, Integer y, Integer w, Integer h, int scale) {
        return temp(prepare(capture(x, y, w, h), null, null, null, null, scale, "none"));
    }

    private static BufferedImage readFile(Path p) {
        if (!Files.isRegularFile(p)) throw new ActionException("FILE.NOT_FOUND", "Image not found: " + p, "Check the path.");
        try {
            BufferedImage img = ImageIO.read(p.toFile());
            if (img == null) throw new ActionException("OCR.UNSUPPORTED_IMAGE", "Not a readable image: " + p, "Use PNG, JPG, BMP or GIF.");
            return img;
        } catch (IOException e) { throw new ActionException("FILE.IO_ERROR", "Cannot read " + p + ": " + e.getMessage(), "Check the file permissions.", true); }
    }

    /** OCR of an image in memory, such as a rendered PDF page (the PDF toolkit's read_text_ocr), then the marker filter. */
    public static String readText(ActionContext ctx, BufferedImage img, String lang, int psm, String after, String before, boolean trim) {
        return filterText(ocr(ctx, img, lang, psm, true), after, before, trim);
    }

    /** OCR of an image after the optional preparation; the temporary file is always removed. */
    private static String ocr(ActionContext ctx, BufferedImage img, String lang, int psm, boolean enlarged) {
        checkLanguage(lang);
        Path p = temp(img);
        try { return tess(ctx, p, lang, psm, false, enlarged).stdout(); }
        finally { try { Files.deleteIfExists(p); } catch (IOException ignored) { } }
    }

    private static boolean plain(Integer x, Integer y, Integer w, Integer h, double scale, String mode) {
        return x == null && y == null && w == null && h == null && scale == 1 && (mode == null || mode.equalsIgnoreCase("none"));
    }

    private static final String D_LANG = "Tesseract language(s), e.g. eng, deu or eng+fra.";
    private static final String D_PSM = "Page layout mode: 3 automatic, 6 single block, 7 single line, 11 sparse text.";
    private static final String D_AFTER = "Keep only the text after the first occurrence of this marker, e.g. Invoice number:.";
    private static final String D_BEFORE = "Keep only the text before this marker (searched after the after_text marker).";
    private static final String D_TRIM = "Remove spaces and line breaks at the start and end of the result.";
    private static final String D_SCALE = "Enlarge the image by this factor (1 to 5) before reading; 2 or 3 helps with small text.";
    private static final String D_MODE = "Prepare the image: none, gray, or black_white (a simple threshold that often helps with coloured backgrounds).";

    public Map<String, Object> readImage(ActionContext ctx, String path, String lang, int psm) {
        return readImage(ctx, path, lang, psm, null, null, true, 1, "none", null, null, null, null);
    }

    /** Lists the languages of the OCR built into Windows (its language tags, e.g. en-US). */
    static final String WINDOWS_LANGUAGES = """
            $ErrorActionPreference = 'Stop'
            [void][Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType = WindowsRuntime]
            Write-Output ('OOA_LANGS ' + (([Windows.Media.Ocr.OcrEngine]::AvailableRecognizerLanguages | ForEach-Object { $_.LanguageTag }) -join ','))
            """;

    /** Adds the OCR language capability of Windows (needs administrator rights and Windows Update or a local source). */
    static final String WINDOWS_ADD_LANGUAGE = """
            $ErrorActionPreference = 'Stop'
            $tag = $args[0]
            $cap = Get-WindowsCapability -Online | Where-Object { $_.Name -like ('Language.OCR~~~' + $tag + '~*') } | Select-Object -First 1
            if (-not $cap) { Write-Output 'OOA_NO_CAPABILITY'; exit 3 }
            if ($cap.State -eq 'Installed') { Write-Output 'OOA_ALREADY'; exit 0 }
            Add-WindowsCapability -Online -Name $cap.Name | Out-Null
            Write-Output 'OOA_ADDED'
            """;

    /** Runs a PowerShell script from a temporary file, with arguments (never inside the script). */
    static ProcessRunner.Result powershell(ActionContext ctx, String script, List<String> args, double timeout) {
        java.nio.file.Path file = null;
        try {
            file = java.nio.file.Files.createTempFile("ooa-ocr-", ".ps1");
            java.nio.file.Files.writeString(file, "\uFEFF" + ScriptPackage.UTF8_PREAMBLE + "\n" + script, java.nio.charset.StandardCharsets.UTF_8);
            List<String> cmd = new ArrayList<>(List.of("powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", file.toString()));
            cmd.addAll(args);
            return ProcessRunner.run(ctx, cmd, null, null, timeout, null, java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new ActionException("FILE.IO_ERROR", "Cannot write the OCR script: " + e.getMessage(), "Check that the file or folder exists, is not open in another program, and that the runner's account may read and write it.", true);
        } finally { if (file != null) try { java.nio.file.Files.deleteIfExists(file); } catch (java.io.IOException ignored) { } }
    }

    @Action(id = "engine_status", name = "Get OCR engines", category = "OCR", idempotent = true, timeoutSeconds = 120,
            description = "Show which OCR engines this runner has (the OCR built into Windows, and Tesseract when installed) and their languages, e.g. to check a runner before a run.")
    @Output(name = "engine", type = OoaType.STRING, description = "The engine OCR steps use here: tesseract, windows or none.")
    @Output(name = "windows_languages", type = OoaType.LIST, description = "Language tags the Windows OCR engine reads, e.g. en-US; empty when not on Windows 10 or later.")
    @Output(name = "tesseract_languages", type = OoaType.LIST, description = "Tesseract languages, e.g. eng, deu; empty when Tesseract is not installed.")
    @Output(name = "tesseract_path", type = OoaType.STRING, description = "The Tesseract program used, when installed.")
    public Map<String, Object> engineStatus(ActionContext ctx) {
        List<Object> tLangs = new ArrayList<>();
        String tPath = "";
        try {
            ProcessRunner.Result r = ProcessRunner.run(ctx, List.of(exe(), "--list-langs"), null, null, 30);
            if (r.exitCode() == 0) {
                tPath = exe();
                for (String line : (r.stdout() + "\n" + r.stderr()).split("\\R")) {
                    String l = line.strip();
                    if (!l.isEmpty() && l.matches("^[A-Za-z_]+$") && !l.equalsIgnoreCase("osd")) tLangs.add(l);
                }
            }
        } catch (ActionException notInstalled) { /* no Tesseract */ }
        List<Object> wLangs = new ArrayList<>();
        if (ProcessRunner.WINDOWS) {
            ProcessRunner.Result r = powershell(ctx, WINDOWS_LANGUAGES, List.of(), 60);
            int at = r.stdout().indexOf("OOA_LANGS ");
            if (at >= 0) for (String t : r.stdout().substring(at + 10).strip().split(",")) if (!t.isBlank()) wLangs.add(t.strip());
        }
        String e = engine();
        String used = e.equals("tesseract") ? (tPath.isEmpty() ? "none" : "tesseract") : e.equals("windows") ? (wLangs.isEmpty() ? "none" : "windows")
                : !tPath.isEmpty() ? "tesseract" : !wLangs.isEmpty() ? "windows" : "none";
        return Map.of("engine", used, "windows_languages", wLangs, "tesseract_languages", tLangs, "tesseract_path", tPath);
    }

    @Action(id = "add_windows_language", name = "Add OCR language to Windows", category = "OCR", timeoutSeconds = 1800,
            description = "Install the OCR language pack of the OCR built into Windows (e.g. de-DE), so OCR steps can read that language without Tesseract. Needs administrator rights.",
            panel = "language")
    @Output(name = "status", type = OoaType.STRING, description = "added or already_installed.")
    public Map<String, Object> addWindowsLanguage(ActionContext ctx,
            @Input(name = "language", type = OoaType.STRING, example = "de-DE", description = "Windows language tag, e.g. de-DE, fr-FR or ja-JP.") String language) {
        if (!ProcessRunner.WINDOWS) throw new ActionException("SYSTEM.WINDOWS_ONLY", "Windows OCR languages exist only on Windows", "Install Tesseract and its language data on this runner instead.");
        if (language == null || !language.strip().matches("^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,2}$"))
            throw new ActionException("OCR.BAD_LANGUAGE", "Invalid language tag '" + language + "'", "Use a tag such as de-DE or fr-FR.");
        ProcessRunner.Result r = powershell(ctx, WINDOWS_ADD_LANGUAGE, List.of(language.strip()), 1800);
        String out = r.stdout();
        if (out.contains("OOA_ADDED")) return Map.of("status", "added");
        if (out.contains("OOA_ALREADY")) return Map.of("status", "already_installed");
        if (out.contains("OOA_NO_CAPABILITY")) throw new ActionException("OCR.LANGUAGE_UNAVAILABLE", "Windows has no OCR language pack for " + language, "Check the tag; Get OCR engines lists the installed ones.");
        String why = (r.stderr().isBlank() ? out : r.stderr()).strip();
        if (why.contains("elevation") || why.contains("Access is denied") || why.contains("requires elevation"))
            throw new ActionException("OCR.ACCESS_DENIED", "Adding a Windows language needs administrator rights", "Run the step on a runner with administrator rights, or ask IT to add the OCR language.");
        throw new ActionException("OCR.LANGUAGE_FAILED", "Could not add the OCR language " + language + ": " + ApplicationPackage.tail(why), "Check the runner can reach Windows Update.", true);
    }

    /** G4: how a PDF is read with OCR; the PDF toolkit sets it (this module cannot render PDFs itself). */
    public interface PdfOcr {
        Map<String, Object> read(ActionContext ctx, String path, Object password, String pages, String lang, int psm, String after, String before, boolean trim);
    }

    public static volatile PdfOcr pdfOcr;

    static boolean isPdf(Path p) { return p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf"); }

    static Map<String, Object> readPdf(ActionContext ctx, Path p, Object password, String pages, String lang, int psm, String after, String before, boolean trim) {
        if (pdfOcr == null) try { Class.forName("com.oneofficeautomation.packages.pdf.PdfPackage", true, OcrPackage.class.getClassLoader()); } catch (ClassNotFoundException | LinkageError ignored) { }
        PdfOcr r = pdfOcr;
        if (r == null) throw new ActionException("OCR.NO_PDF", "Reading PDFs needs the PDF toolkit, which is not installed on this runner", "Install the PDF toolkit, or turn the PDF into images first.");
        Map<String, Object> m = r.read(ctx, p.toString(), password, pages, lang, psm, after, before, trim);
        return Map.of("text", m.getOrDefault("text", ""));
    }

    public Map<String, Object> readImage(ActionContext ctx, String path, String lang, int psm, String after, String before, boolean trim, double scale, String mode,
                                         Integer x, Integer y, Integer w, Integer h) {
        return readImage(ctx, path, lang, psm, after, before, trim, scale, mode, x, y, w, h, null, null);
    }

    @Action(id = "read_image", name = "Read text from image", category = "OCR", idempotent = true, timeoutSeconds = 300, capabilities = "filesystem",
            description = "Extract text from an image file (PNG, JPG, TIFF, BMP) or a PDF, or from a region of an image, optionally keeping only the text between two markers.",
            panel = "path, [The PDF has a password: password], [Only some PDF pages: pages], [Keep only part of the text: after_text, before_text], trim, language | [Read only an area: x, y, width, height], page_mode, scale, image_mode")
    @Output(name = "text", type = OoaType.STRING, description = "Recognised text.")
    public Map<String, Object> readImage(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Image file.") String path,
            @Input(name = "language", type = OoaType.STRING, required = false, defaultValue = "\"eng\"", description = D_LANG) String lang,
            @Input(name = "page_mode", type = OoaType.NUMBER, required = false, defaultValue = "3", min = 0, max = 13, description = D_PSM) int psm,
            @Input(name = "after_text", type = OoaType.STRING, required = false, description = D_AFTER) String after,
            @Input(name = "before_text", type = OoaType.STRING, required = false, description = D_BEFORE) String before,
            @Input(name = "trim", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = D_TRIM) boolean trim,
            @Input(name = "scale", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, max = 5, description = D_SCALE) double scale,
            @Input(name = "image_mode", type = OoaType.STRING, required = false, defaultValue = "\"none\"", enumValues = {"none", "gray", "black_white"}, description = D_MODE) String mode,
            @Input(name = "x", type = OoaType.NUMBER, required = false, description = "Region left in pixels; the whole image when the region is empty.") Integer x,
            @Input(name = "y", type = OoaType.NUMBER, required = false, description = "Region top in pixels.") Integer y,
            @Input(name = "width", type = OoaType.NUMBER, required = false, description = "Region width in pixels.") Integer w,
            @Input(name = "height", type = OoaType.NUMBER, required = false, description = "Region height in pixels.") Integer h,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "A PDF's password (G4).") Object password,
            @Input(name = "pages", type = OoaType.STRING, required = false, example = "1,3,5-7", description = "A PDF's pages to read, e.g. 1,3,5-7; every page when empty (G4).") String pages) {
        Path p = ctx.resolvePath(path);
        if (!Files.isRegularFile(p)) throw new ActionException("FILE.NOT_FOUND", "Image not found: " + p, "Check the path.");
        if (isPdf(p)) return readPdf(ctx, p, password, pages, lang, psm, after, before, trim);
        String raw = plain(x, y, w, h, scale, mode) ? tess(ctx, p, lang, psm, false, false).stdout() : ocr(ctx, prepare(readFile(p), x, y, w, h, scale, mode), lang, psm, scale > 1);
        return Map.of("text", filterText(raw, after, before, trim));
    }

    /** Downloads a file over http or https (an image or a PDF), refusing other schemes. */
    static byte[] fetch(String url, int timeoutSeconds) {
        URI u;
        try { u = URI.create(url.trim()); } catch (IllegalArgumentException e) { throw new ActionException("OCR.BAD_URL", "'" + url + "' is not a URL", "Use an http or https address."); }
        if (u.getScheme() == null || !(u.getScheme().equalsIgnoreCase("http") || u.getScheme().equalsIgnoreCase("https")))
            throw new ActionException("OCR.BAD_URL", "Only http and https image addresses are supported", "Download the file first for other locations.");
        try {
            HttpClient c = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(timeoutSeconds)).build();
            HttpResponse<byte[]> r = c.send(HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(timeoutSeconds)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() / 100 != 2) throw new ActionException("OCR.DOWNLOAD_FAILED", "The server answered " + r.statusCode() + " for " + u, "Check the address is reachable without signing in.", r.statusCode() >= 500);
            return r.body();
        } catch (IOException e) {
            throw new ActionException("OCR.DOWNLOAD_FAILED", "Cannot download " + u + ": " + e.getMessage(), "Check the address and the network.", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ActionException("RUN.CANCELLED", "Interrupted", "The run was stopped before this step finished. Run the agent again when it should go on.");
        }
    }

    /** Downloads an image over http or https, refusing other schemes and anything that is not an image. */
    static BufferedImage download(String url, int timeoutSeconds) {
        URI u;
        try { u = URI.create(url.trim()); } catch (IllegalArgumentException e) { throw new ActionException("OCR.BAD_URL", "'" + url + "' is not a URL", "Use an http or https address."); }
        if (u.getScheme() == null || !(u.getScheme().equalsIgnoreCase("http") || u.getScheme().equalsIgnoreCase("https")))
            throw new ActionException("OCR.BAD_URL", "Only http and https image addresses are supported", "Download the file first for other locations.");
        try {
            HttpClient c = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(timeoutSeconds)).build();
            HttpResponse<byte[]> r = c.send(HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(timeoutSeconds)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() / 100 != 2) throw new ActionException("OCR.DOWNLOAD_FAILED", "The server answered " + r.statusCode() + " for " + u, "Check the address is reachable without signing in.", r.statusCode() >= 500);
            BufferedImage img = ImageIO.read(new java.io.ByteArrayInputStream(r.body()));
            if (img == null) throw new ActionException("OCR.UNSUPPORTED_IMAGE", "The address did not return a readable image", "Use the direct address of a PNG, JPG, BMP or GIF image.");
            return img;
        } catch (IOException e) {
            throw new ActionException("OCR.DOWNLOAD_FAILED", "Cannot download " + u + ": " + e.getMessage(), "Check the address and the network.", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ActionException("RUN.CANCELLED", "Interrupted", "The run was stopped before this step finished. Run the agent again when it should go on.");
        }
    }

    public Map<String, Object> readUrl(ActionContext ctx, String url, String lang, int psm, String after, String before, boolean trim, double scale, String mode, int timeout) {
        return readUrl(ctx, url, lang, psm, after, before, trim, scale, mode, timeout, null, null);
    }

    @Action(id = "read_url", name = "Read text from image URL", category = "OCR", idempotent = true, timeoutSeconds = 300, capabilities = "network",
            description = "Download an image or a PDF from an http or https address and extract its text, optionally keeping only the text between two markers.",
            panel = "url, [The PDF has a password: password], [Only some PDF pages: pages], [Keep only part of the text: after_text, before_text], trim, language | page_mode, scale, image_mode, timeout_seconds")
    @Output(name = "text", type = OoaType.STRING, description = "Recognised text.")
    public Map<String, Object> readUrl(ActionContext ctx,
            @Input(name = "url", type = OoaType.STRING, example = "https://example.com/scan.png", description = "Address of the image.") String url,
            @Input(name = "language", type = OoaType.STRING, required = false, defaultValue = "\"eng\"", description = D_LANG) String lang,
            @Input(name = "page_mode", type = OoaType.NUMBER, required = false, defaultValue = "3", min = 0, max = 13, description = D_PSM) int psm,
            @Input(name = "after_text", type = OoaType.STRING, required = false, description = D_AFTER) String after,
            @Input(name = "before_text", type = OoaType.STRING, required = false, description = D_BEFORE) String before,
            @Input(name = "trim", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = D_TRIM) boolean trim,
            @Input(name = "scale", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, max = 5, description = D_SCALE) double scale,
            @Input(name = "image_mode", type = OoaType.STRING, required = false, defaultValue = "\"none\"", enumValues = {"none", "gray", "black_white"}, description = D_MODE) String mode,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "60", min = 1, description = "Maximum time for the download.") int timeout,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "A PDF's password (G4).") Object password,
            @Input(name = "pages", type = OoaType.STRING, required = false, example = "1,3,5-7", description = "A PDF's pages to read, e.g. 1,3,5-7; every page when empty (G4).") String pages) {
        checkLanguage(lang);
        byte[] body = fetch(url, Math.max(1, timeout));
        if (body.length > 4 && new String(body, 0, 5, java.nio.charset.StandardCharsets.ISO_8859_1).startsWith("%PDF")) {
            Path tmp = null;
            try {
                tmp = Files.createTempFile(ctx.workDir(), "ooa-ocr-", ".pdf");
                Files.write(tmp, body);
                return readPdf(ctx, tmp, password, pages, lang, psm, after, before, trim);
            } catch (IOException e) { throw new ActionException("FILE.IO_ERROR", e.getMessage(), "Check that the agent's folder may be written.");
            } finally { if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { } }
        }
        BufferedImage img;
        try { img = ImageIO.read(new java.io.ByteArrayInputStream(body)); } catch (IOException e) { img = null; }
        if (img == null) throw new ActionException("OCR.UNSUPPORTED_IMAGE", "The address did not return a readable image or PDF", "Use the direct address of a PNG, JPG, BMP, GIF image or a PDF.");
        return Map.of("text", filterText(ocr(ctx, prepare(img, null, null, null, null, scale, mode), lang, psm, scale > 1), after, before, trim));
    }

    public Map<String, Object> readScreen(ActionContext ctx, Integer x, Integer y, Integer w, Integer h, String lang, int psm) {
        return readScreen(ctx, x, y, w, h, lang, psm, null, null, true, 2, "none", 0);
    }

    /** Read text from screen without a window (the signature before window was added). */
    public Map<String, Object> readScreen(ActionContext ctx, Integer x, Integer y, Integer w, Integer h, String lang, int psm,
            String after, String before, boolean trim, double scale, String mode, int waitMs) {
        return readScreen(ctx, x, y, w, h, lang, psm, after, before, trim, scale, mode, waitMs, null);
    }

    @Action(id = "read_with_cloud", name = "Read text (cloud)", category = "OCR", timeoutSeconds = 600, capabilities = {"filesystem", "network"},
            description = "Read an image or PDF, or an area of the screen, with Azure AI Document Intelligence (printed and handwritten text) or Google Vision, "
                    + "through a session from that toolkit's Connect step.",
            panel = "engine, (Read: A file = path / The screen = x, y, width, height), session | language")
    @Output(name = "text", type = OoaType.STRING, description = "The text read, in reading order.")
    @Output(name = "engine", type = OoaType.STRING, description = "The engine that read it.")
    public Map<String, Object> readWithCloud(ActionContext ctx,
            @Input(name = "engine", type = OoaType.STRING, defaultValue = "\"azure\"", enumValues = {"azure", "google"},
                    description = "azure: Document Intelligence's read model, which also reads handwriting; google: Vision text detection.") String engine,
            @Input(name = "path", type = OoaType.FILE, required = false, description = "An image or PDF file; the screen when empty.") String path,
            @Input(name = "x", type = OoaType.NUMBER, required = false, visibleWhen = "path=", description = "Screen area left (whole screen when empty).") Integer x,
            @Input(name = "y", type = OoaType.NUMBER, required = false, visibleWhen = "path=", description = "Screen area top.") Integer y,
            @Input(name = "width", type = OoaType.NUMBER, required = false, visibleWhen = "path=", description = "Screen area width.") Integer w,
            @Input(name = "height", type = OoaType.NUMBER, required = false, visibleWhen = "path=", description = "Screen area height.") Integer h,
            @Input(name = "session", type = OoaType.STRING, required = false, description = "The session from Azure AI services > Connect or Google Cloud AI > Connect; the only one open when empty.") String session,
            @Input(name = "language", type = OoaType.STRING, required = false, example = "en", description = "A language hint (en-US for Azure, en for Google); detected when empty.") String lang) {
        String file = path;
        Path shot = null;
        try {
            if (file == null || file.isBlank()) {
                shot = Files.createTempFile(ctx.workDir(), "ooa-ocr-", ".png");
                ImageIO.write(capture(x, y, w, h), "png", shot.toFile());
                file = shot.toString();
            }
            String e = engine == null ? "azure" : engine.strip().toLowerCase(Locale.ROOT);
            Map<String, Object> r = switch (e) {
                case "azure" -> new AzureAiPackage().documentRead(ctx, session == null || session.isBlank() ? "azure_ai" : session, file, null, lang, 120);
                case "google" -> new GoogleAiPackage().visionOcr(ctx, session == null || session.isBlank() ? "google_ai" : session, file, "document",
                        lang == null || lang.isBlank() ? null : List.of(lang));
                default -> throw new ActionException("OCR.BAD_ENGINE", "The cloud engine is azure or google", "Set the cloud engine to azure or google.");
            };
            return Map.of("text", String.valueOf(r.getOrDefault("text", "")), "engine", e);
        } catch (IOException ex) {
            throw new ActionException("OCR.SCREEN", "Cannot keep the screen picture: " + ex.getMessage(), "Check that the runner's temporary folder has space and may be written.");
        } finally {
            if (shot != null) try { Files.deleteIfExists(shot); } catch (IOException ignored) { }
        }
    }

    @Action(id = "read_screen", name = "Read text from screen", category = "OCR", timeoutSeconds = 300, capabilities = "desktop",
            description = "Capture the screen (or a region) and extract its text, optionally keeping only the text between two markers; for Citrix and applications without accessible controls.",
            panel = "(Read from: The whole screen = / One window = window), [Read only an area: x, y, width, height], wait_ms, [Keep only part of the text: after_text, before_text], trim, language | page_mode, scale, image_mode")
    @Output(name = "text", type = OoaType.STRING, description = "Recognised text.")
    public Map<String, Object> readScreen(ActionContext ctx,
            @Input(name = "x", type = OoaType.NUMBER, required = false, description = "Region left (whole screen when empty).") Integer x,
            @Input(name = "y", type = OoaType.NUMBER, required = false, description = "Region top.") Integer y,
            @Input(name = "width", type = OoaType.NUMBER, required = false, description = "Region width.") Integer w,
            @Input(name = "height", type = OoaType.NUMBER, required = false, description = "Region height.") Integer h,
            @Input(name = "language", type = OoaType.STRING, required = false, defaultValue = "\"eng\"", description = D_LANG) String lang,
            @Input(name = "page_mode", type = OoaType.NUMBER, required = false, defaultValue = "6", min = 0, max = 13, description = D_PSM) int psm,
            @Input(name = "after_text", type = OoaType.STRING, required = false, description = D_AFTER) String after,
            @Input(name = "before_text", type = OoaType.STRING, required = false, description = D_BEFORE) String before,
            @Input(name = "trim", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = D_TRIM) boolean trim,
            @Input(name = "scale", type = OoaType.NUMBER, required = false, defaultValue = "2", min = 1, max = 5, description = D_SCALE) double scale,
            @Input(name = "image_mode", type = OoaType.STRING, required = false, defaultValue = "\"none\"", enumValues = {"none", "gray", "black_white"}, description = D_MODE) String mode,
            @Input(name = "wait_ms", type = OoaType.NUMBER, required = false, defaultValue = "0", newStepDefault = "300", min = 0, description = "Wait this many milliseconds before capturing, e.g. 1000 for a slow remote session.") int waitMs,
            @Input(name = "window", type = OoaType.STRING, required = false, example = "Invoice entry*",
                    description = "Read from this window (title text, a pattern with * or ?, or re:regex): it is brought to the front and x, y are measured from its top-left corner; the whole window when the area is empty.") String window) {
        checkLanguage(lang);
        boolean inWindow = window != null && !window.isBlank();
        if (inWindow) checkWindowArea(x, y, w, h);   // before the window is touched
        int[] wb = inWindow ? DesktopPackage.focusWindow(window, true) : null;
        pause(ctx, Math.max(waitMs, inWindow ? 200 : 0));   // a window brought to the front needs a moment to repaint
        BufferedImage shot;
        if (inWindow) { Rectangle r = windowRegion(x, y, w, h, wb); shot = capture(r.x, r.y, r.width, r.height); }
        else shot = capture(x, y, w, h);
        return Map.of("text", filterText(ocr(ctx, prepare(shot, null, null, null, null, scale, mode), lang, psm, scale > 1), after, before, trim));
    }

    /**
     * The screen rectangle to read inside a window {left, top, width, height}: the area measured from the window's
     * top-left corner, or the whole window when the area is empty. A partly given area fills the rest from the window.
     */
    static Rectangle windowRegion(Integer x, Integer y, Integer w, Integer h, int[] window) {
        checkWindowArea(x, y, w, h);
        int ox = x == null ? 0 : x, oy = y == null ? 0 : y;
        int width = w == null ? window[2] - ox : w, height = h == null ? window[3] - oy : h;
        if (width <= 0 || height <= 0)
            throw new ActionException("OCR.BAD_REGION", "The area starts outside the window (" + window[2] + "x" + window[3] + ")", "Check x and y against the window's size.");
        return new Rectangle(window[0] + ox, window[1] + oy, width, height);
    }

    /** An area inside a window: positive width and height, x and y not negative. */
    static void checkWindowArea(Integer x, Integer y, Integer w, Integer h) {
        if ((w != null && w <= 0) || (h != null && h <= 0))
            throw new ActionException("OCR.BAD_REGION", "The area's width and height must be above 0", "Set a positive width and height, or leave the area empty for the whole window.");
        if ((x != null && x < 0) || (y != null && y < 0))
            throw new ActionException("OCR.BAD_REGION", "x and y inside a window must be 0 or more", "Measure x and y from the window's top-left corner.");
    }

    private static void pause(ActionContext ctx, int ms) {
        if (ms <= 0) return;
        long end = System.nanoTime() + ms * 1_000_000L;
        while (System.nanoTime() < end) {
            ctx.checkCancelled();
            try { Thread.sleep(Math.min(100, Math.max(1, (end - System.nanoTime()) / 1_000_000))); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new ActionException("RUN.CANCELLED", "Interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
        }
    }

    public Map<String, Object> findInImage(ActionContext ctx, String path, String text, String lang) { return findInImage(ctx, path, text, lang, 1); }

    @Action(id = "find_text_in_image", name = "Find text in image", category = "OCR", idempotent = true, timeoutSeconds = 300, capabilities = "filesystem",
            description = "Locate a word or phrase in an image, or its n-th appearance; returns whether it was found, its centre and how often it appears.",
            panel = "path, text, occurrence | language")
    @Output(name = "found", type = OoaType.BOOLEAN, description = "True when found.")
    @Output(name = "x", type = OoaType.NUMBER, description = "Centre x.")
    @Output(name = "y", type = OoaType.NUMBER, description = "Centre y.")
    @Output(name = "count", type = OoaType.NUMBER, description = "How many times the phrase appears in the image.")
    public Map<String, Object> findInImage(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Image file.") String path,
            @Input(name = "text", type = OoaType.STRING, description = "Word or phrase to find.") String text,
            @Input(name = "language", type = OoaType.STRING, required = false, defaultValue = "\"eng\"", description = D_LANG) String lang,
            @Input(name = "occurrence", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "Which appearance to return, counting in reading order from 1.") int occurrence) {
        List<int[]> all = locateAll(words(tess(ctx, ctx.resolvePath(path), lang, 11, true, false).stdout()), text);
        int[] box = occurrence >= 1 && occurrence <= all.size() ? all.get(occurrence - 1) : null;
        BigDecimal count = BigDecimal.valueOf(all.size());
        return box == null ? Out.of("found", false, "x", null, "y", null, "count", count)
                : Out.of("found", true, "x", BigDecimal.valueOf(box[0] + box[2] / 2), "y", BigDecimal.valueOf(box[1] + box[3] / 2), "count", count);
    }

    /** Mouse button mask for left, right or middle. */
    static int button(String button) {
        return switch (button == null ? "left" : button.toLowerCase(Locale.ROOT)) {
            case "left" -> InputEvent.BUTTON1_DOWN_MASK;
            case "right" -> InputEvent.BUTTON3_DOWN_MASK;
            case "middle" -> InputEvent.BUTTON2_DOWN_MASK;
            default -> throw new ActionException("DESKTOP.BAD_BUTTON", "Button must be left, right or middle, not '" + button + "'", "Use left, right or middle.");
        };
    }

    public Map<String, Object> clickText(ActionContext ctx, String text, boolean dbl, String lang) { return clickText(ctx, text, dbl, lang, 1, "left", 0, 0); }

    @Action(id = "click_text", name = "Click text on screen", category = "OCR", timeoutSeconds = 300, capabilities = "desktop",
            description = "Find a word or phrase (or its n-th appearance) on the screen with OCR and click it with the chosen button, optionally offset from its centre (OCR.TEXT_NOT_FOUND when absent).",
            panel = "text, double_click, occurrence | button, offset_x, offset_y, language")
    @Output(name = "x", type = OoaType.NUMBER, description = "Clicked x.")
    @Output(name = "y", type = OoaType.NUMBER, description = "Clicked y.")
    public Map<String, Object> clickText(ActionContext ctx,
            @Input(name = "text", type = OoaType.STRING, description = "Word or phrase to click.") String text,
            @Input(name = "double_click", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Double-click.") boolean dbl,
            @Input(name = "language", type = OoaType.STRING, required = false, defaultValue = "\"eng\"", description = D_LANG) String lang,
            @Input(name = "occurrence", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "Which appearance to click, counting in reading order from 1.") int occurrence,
            @Input(name = "button", type = OoaType.STRING, required = false, defaultValue = "\"left\"", enumValues = {"left", "right", "middle"}, description = "Mouse button to click with.") String button,
            @Input(name = "offset_x", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "Pixels to the right (negative: left) of the text's centre to click, e.g. to hit a field next to a label.") int offsetX,
            @Input(name = "offset_y", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "Pixels below (negative: above) the text's centre to click.") int offsetY) {
        int mask = button(button);
        Path img = capture(ctx, null, null, null, null, 2);
        int[] box;
        try { box = locate(words(tess(ctx, img, lang, 11, true, true).stdout()), text, occurrence); }
        finally { try { Files.deleteIfExists(img); } catch (IOException ignored) { } }
        if (box == null) throw new ActionException("OCR.TEXT_NOT_FOUND", "'" + text + "' was not found on the screen" + (occurrence > 1 ? " " + occurrence + " times" : ""), "Check the window is visible; try a shorter phrase.", true);
        int cx = (box[0] + box[2] / 2) / 2 + offsetX, cy = (box[1] + box[3] / 2) / 2 + offsetY;  // screen was captured at 2x
        Robot r = DesktopSupport.robot();
        r.mouseMove(cx, cy);
        for (int i = 0; i < (dbl ? 2 : 1); i++) { r.mousePress(mask); r.mouseRelease(mask); r.delay(40); }
        return Out.of("x", BigDecimal.valueOf(cx), "y", BigDecimal.valueOf(cy));
    }

    /** G4: the area next to a label, in screen pixels (the label's box is from a capture at twice the size). */
    static Rectangle beside(int[] labelBox2x, String where, int gap, int width, int height) {
        int lx = labelBox2x[0] / 2, ly = labelBox2x[1] / 2, lw = Math.max(1, labelBox2x[2] / 2), lh = Math.max(1, labelBox2x[3] / 2);
        int h = height > 0 ? height : Math.max(lh + 8, 20);
        return switch (where == null ? "right" : where.strip().toLowerCase(Locale.ROOT)) {
            case "below" -> new Rectangle(lx, ly + lh + gap, width, h);
            case "left" -> new Rectangle(Math.max(0, lx - gap - width), ly - (h - lh) / 2, width, h);
            case "above" -> new Rectangle(lx, Math.max(0, ly - gap - h), width, h);
            case "right" -> new Rectangle(lx + lw + gap, ly - (h - lh) / 2, width, h);
            default -> throw new ActionException("OCR.BAD_INPUT", "where must be right, below, left or above", "Pick where the field sits from its label.");
        };
    }

    @Action(id = "act_near_label", name = "Act next to a label", category = "OCR", timeoutSeconds = 300, capabilities = "desktop",
            description = "Find a label on the screen with OCR (e.g. Invoice number:) and click, type into or read the field next to it: for remote desktops and screens without accessible controls (G4).",
            panel = "label, where, action, text | occurrence, gap, field_width, field_height, language, wait_seconds")
    @Output(name = "text", type = OoaType.STRING, description = "read: the text of the field; otherwise empty.")
    @Output(name = "x", type = OoaType.NUMBER, description = "Centre x of the field on the screen.")
    @Output(name = "y", type = OoaType.NUMBER, description = "Centre y of the field on the screen.")
    public Map<String, Object> actNearLabel(ActionContext ctx,
            @Input(name = "label", type = OoaType.STRING, example = "Invoice number", description = "The label's text as the screen shows it.") String label,
            @Input(name = "where", type = OoaType.STRING, required = false, defaultValue = "\"right\"", enumValues = {"right", "below", "left", "above"}, description = "Where the field is from its label.") String where,
            @Input(name = "action", type = OoaType.STRING, required = false, defaultValue = "\"read\"", enumValues = {"read", "click", "type"}, description = "What to do with the field.") String action,
            @Input(name = "text", type = OoaType.STRING, required = false, acceptsCredential = true, visibleWhen = "action=type", description = "type: the text to type; it may come from the vault.") String text,
            @Input(name = "occurrence", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "Which appearance of the label, counting in reading order from 1.") int occurrence,
            @Input(name = "gap", type = OoaType.NUMBER, required = false, defaultValue = "8", min = 0, description = "Pixels between the label and the field.") int gap,
            @Input(name = "field_width", type = OoaType.NUMBER, required = false, defaultValue = "220", min = 10, description = "Width of the field in pixels.") int width,
            @Input(name = "field_height", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, description = "Height of the field in pixels; a little more than the label when 0.") int height,
            @Input(name = "language", type = OoaType.STRING, required = false, defaultValue = "\"eng\"", description = D_LANG) String lang,
            @Input(name = "wait_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, max = 600, description = "Keep looking for the label this many seconds; 0 looks once.") double wait) {
        if (label == null || label.isBlank()) throw new ActionException("OCR.BAD_INPUT", "Give the label to look for", "Fill in label.");
        int[][] found = new int[1][];
        ctx.keepTrying(wait, () -> {
            Path img = capture(ctx, null, null, null, null, 2);
            try { found[0] = locate(words(tess(ctx, img, lang, 11, true, true).stdout()), label.strip(), Math.max(1, occurrence)); }
            finally { try { Files.deleteIfExists(img); } catch (IOException ignored) { } }
            return found[0] != null;
        });
        if (found[0] == null) throw new ActionException("OCR.TEXT_NOT_FOUND", "The label '" + label + "' was not found on the screen", "Check the window is visible, or try a shorter part of the label.", true);
        Rectangle f = beside(found[0], where, gap, width, height);
        int cx = f.x + f.width / 2, cy = f.y + f.height / 2;
        String a = action == null ? "read" : action.strip().toLowerCase(Locale.ROOT);
        String read = "";
        switch (a) {
            case "read" -> read = String.valueOf(readScreen(ctx, f.x, f.y, f.width, f.height, lang, 7).get("text"));
            case "click", "type" -> {
                Robot r = DesktopSupport.robot();
                r.mouseMove(cx, cy);
                r.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
                r.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
                if (a.equals("type")) {
                    r.delay(150);
                    new DesktopPackage().typeText(ctx, text == null ? "" : text, "paste", 20, null, false, true, 0, null);
                }
            }
            default -> throw new ActionException("OCR.BAD_INPUT", "action must be read, click or type", "Pick one of them.");
        }
        return Out.of("text", read, "x", BigDecimal.valueOf(cx), "y", BigDecimal.valueOf(cy));
    }

    @Condition(id = "text_on_screen", name = "Text is on screen", description = "True when the word or phrase is visible on the screen (OCR).")
    public boolean textOnScreen(ActionContext ctx,
            @Input(name = "text", type = OoaType.STRING, description = "Word or phrase.") String text,
            @Input(name = "language", type = OoaType.STRING, required = false, defaultValue = "\"eng\"", description = D_LANG) String lang) {
        Path img = capture(ctx, null, null, null, null, 2);
        try { return locate(words(tess(ctx, img, lang, 11, true, true).stdout()), text) != null; }
        finally { try { Files.deleteIfExists(img); } catch (IOException ignored) { } }
    }
}
