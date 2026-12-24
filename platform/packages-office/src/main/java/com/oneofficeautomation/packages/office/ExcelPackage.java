package com.oneofficeautomation.packages.office;

import com.oneofficeautomation.sdk.ActionException;

import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.*;
import org.apache.poi.ss.formula.FormulaParser;
import org.apache.poi.ss.formula.FormulaParsingWorkbook;
import org.apache.poi.ss.formula.FormulaRenderer;
import org.apache.poi.ss.formula.FormulaRenderingWorkbook;
import org.apache.poi.ss.formula.FormulaType;
import org.apache.poi.ss.formula.ptg.Area3DPxg;
import org.apache.poi.ss.formula.ptg.AreaPtg;
import org.apache.poi.ss.formula.ptg.AreaPtgBase;
import org.apache.poi.ss.formula.ptg.Ptg;
import org.apache.poi.ss.formula.ptg.Ref3DPxg;
import org.apache.poi.ss.formula.ptg.RefPtg;
import org.apache.poi.ss.formula.ptg.RefPtgBase;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.AreaReference;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.poifs.crypt.HashAlgorithm;
import org.apache.poi.xssf.model.ExternalLinksTable;
import org.apache.poi.xssf.usermodel.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;

/** Read and write .xlsx workbooks without Microsoft Office (Apache POI). */
@OoaPackage(id = "ooa.excel", name = "Excel", version = "1.0.0",
        description = "Read and write .xlsx workbooks without Microsoft Office installed.")
public final class ExcelPackage {
    private static final String CELL = "^[A-Za-z]{1,3}[1-9][0-9]*$";

    /** Workbook session shared by later steps; closed automatically at the end of the run. */
    public static final class WorkbookSession implements AutoCloseable, OpenWorkbook {
        Path path;
        Workbook wb;
        /** Cell or range chosen by go_to_cell / select_range; empty until one of them runs. */
        String selection;
        /** Formulas the last save could not work out without Excel (E1). */
        int unevaluated;
        /** Opened with read_only: saving over the opened file is refused. */
        boolean readOnly;
        /** Opened from OneDrive or SharePoint (X2): the drive path, drive, token and Graph address it is saved back to. */
        String cloudPath, cloudDrive, cloudBase;
        Object cloudToken;
        /** Password the file was opened with; save writes the file encrypted again. */
        String password;
        /** Default for the header input of the table-reading actions, set by open. */
        boolean header = true;
        /** Opened with skip_hidden_sheets: hidden sheets are left out of lists and counts and cannot be used by name. */
        boolean skipHidden;
        /** G3: opened from a .csv or .txt file; Save writes it back as text with this delimiter. */
        Character csvDelimiter;
        WorkbookSession(Path path, Workbook wb) { this.path = path; this.wb = wb; }
        @Override public void close() throws IOException { wb.close(); }

        // G3: the Excel desktop steps work on the open workbook through OpenWorkbook
        @Override public Path file() { return path; }
        @Override public String activeSheet() { return wb.getSheetName(wb.getActiveSheetIndex()); }
        @Override public void writeCopy(Path target) { writeFile(this, target, null); }
        @Override public void replaceWith(Path source) {
            Workbook next = csvDelimiter != null && isCsv(source) ? csvWorkbook(readCsvText(source), csvDelimiter, stem(path)) : load(source, null);
            Workbook old = wb;
            wb = next;
            selection = null;
            try { old.close(); } catch (IOException ignored) { }
        }
        @Override public void save() {
            if (readOnly) throw new ActionException("EXCEL.READ_ONLY", "The workbook was opened read-only", "Turn off save, or open the workbook without read_only.");
            writeFile(this, path, password);
        }
    }

    /** The step's workbook: its session, or the one open workbook when the step keeps the default name (T1). */
    private static WorkbookSession session(ActionContext ctx, String name) { return ctx.sessionOrOnly(name, "excel", WorkbookSession.class); }

    private static Sheet sheet(WorkbookSession s, String name) {
        if (name == null || name.isBlank()) return s.wb.getSheetAt(s.wb.getActiveSheetIndex());
        Sheet sh = s.wb.getSheet(name);
        if (sh == null || (s.skipHidden && hidden(s, s.wb.getSheetIndex(sh)))) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < s.wb.getNumberOfSheets(); i++) if (!s.skipHidden || !hidden(s, i)) names.add(s.wb.getSheetName(i));
            throw new ActionException("EXCEL.NO_SHEET", "Sheet '" + name + "' not found" + (sh != null ? " among the visible sheets (the workbook was opened to skip hidden sheets)" : ""),
                    "Sheets: " + String.join(", ", names) + ".");
        }
        return sh;
    }

    private static boolean hidden(WorkbookSession s, int idx) { return s.wb.isSheetHidden(idx) || s.wb.isSheetVeryHidden(idx); }

    private static Cell cell(Sheet sh, String address, boolean create) {
        CellReference ref = new CellReference(address.toUpperCase(Locale.ROOT));
        Row row = sh.getRow(ref.getRow());
        if (row == null) { if (!create) return null; row = sh.createRow(ref.getRow()); }
        Cell c = row.getCell(ref.getCol());
        if (c == null && create) c = row.createCell(ref.getCol());
        return c;
    }

    static Object read(Cell c, FormulaEvaluator ev) {
        if (c == null) return null;
        CellType t = c.getCellType();
        if (t == CellType.FORMULA) {
            CellValue v = ev.evaluate(c);
            if (v == null) return null;
            return switch (v.getCellType()) {
                case NUMERIC -> DateUtil.isCellDateFormatted(c) ? c.getLocalDateTimeCellValue() : num(v.getNumberValue());
                case STRING -> v.getStringValue();
                case BOOLEAN -> v.getBooleanValue();
                case ERROR -> "#ERROR";
                default -> null;
            };
        }
        return switch (t) {
            case NUMERIC -> DateUtil.isCellDateFormatted(c) ? c.getLocalDateTimeCellValue() : num(c.getNumericCellValue());
            case STRING -> c.getStringCellValue();
            case BOOLEAN -> c.getBooleanCellValue();
            case ERROR -> "#ERROR";
            default -> null;
        };
    }

    private static BigDecimal num(double d) {
        BigDecimal b = new BigDecimal(Double.toString(d)).stripTrailingZeros();
        return b.scale() < 0 ? b.setScale(0) : b;
    }

    private static void write(WorkbookSession s, Cell c, Object v) {
        Object x = v instanceof SecureString ? null : v;
        if (x == null) c.setBlank();
        else if (x instanceof BigDecimal d) c.setCellValue(d.doubleValue());
        else if (x instanceof Number n) c.setCellValue(n.doubleValue());
        else if (x instanceof Boolean b) c.setCellValue(b);
        else if (x instanceof LocalDateTime t) {
            c.setCellValue(t);
            CellStyle st = s.wb.createCellStyle();
            st.setDataFormat(s.wb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd hh:mm"));
            c.setCellStyle(st);
        } else c.setCellValue(Values.text(x));
    }

    public Map<String, Object> open(ActionContext ctx, String path, String session, boolean create) {
        return open(ctx, path, session, create, null, false, null, true);
    }

    public Map<String, Object> open(ActionContext ctx, String path, String session, boolean create, String sheet, boolean readOnly, Object password, boolean header) {
        return open(ctx, path, session, create, sheet, readOnly, password, header, null, null, null);
    }

    static final String CLOUD = "onedrive:";

    /** The OneDrive/SharePoint path of "onedrive:Folder/Book.xlsx", or null for a local path. */
    static String cloudPath(String path) {
        if (path == null || !path.regionMatches(true, 0, CLOUD, 0, CLOUD.length())) return null;
        String r = path.substring(CLOUD.length()).replace('\\', '/').replaceAll("^/+", "");
        if (r.isBlank() || r.contains("..")) throw new ActionException("EXCEL.BAD_PATH", "Give the workbook's path in the drive after onedrive:, for example onedrive:Reports/2026/sales.xlsx", "Write the path after onedrive:, for example onedrive:Reports/2026/sales.xlsx.");
        return r;
    }

    public Map<String, Object> open(ActionContext ctx, String path, String session, boolean create, String sheet, boolean readOnly, Object password, boolean header,
                                    Object accessToken, String drive, String graphUrl) {
        return open(ctx, path, session, create, sheet, readOnly, password, header, accessToken, drive, graphUrl, null, false, null, null, false, false);
    }

    /** A link copied from SharePoint or OneDrive in the browser (or Excel's File > Info > Copy path). */
    static boolean shareUrl(String path) { return com.oneofficeautomation.packages.Microsoft365Package.isShareLink(path); }

    /** The drive and the path inside it of a pasted SharePoint or OneDrive link: {"drives/{id}", "Folder/Book.xlsx", id}. */
    static String[] resolveShareUrl(ActionContext ctx, Object token, String url, String graph) {
        return com.oneofficeautomation.packages.Microsoft365Package.shareLink(ctx, token, url, graph);
    }

    /** The write-access password stored in an .xlsx (Excel's "password to modify"); empty when none. */
    static boolean hasEditPassword(Workbook wb) {
        return wb instanceof XSSFWorkbook x && x.getCTWorkbook().isSetFileSharing()
                && (x.getCTWorkbook().getFileSharing().isSetHashValue() || x.getCTWorkbook().getFileSharing().isSetReservationPassword());
    }

    /** True when the password is the workbook's password to modify (salted hash, or the older 16-bit one). */
    static boolean editPasswordMatches(Workbook wb, String password) {
        if (!(wb instanceof XSSFWorkbook x) || !x.getCTWorkbook().isSetFileSharing()) return true;
        var fs = x.getCTWorkbook().getFileSharing();
        if (fs.isSetHashValue() && fs.isSetSaltValue()) {
            HashAlgorithm alg = HashAlgorithm.fromString(fs.isSetAlgorithmName() ? fs.getAlgorithmName() : "SHA-512");
            int spin = fs.isSetSpinCount() ? (int) fs.getSpinCount() : 100_000;
            byte[] want = org.apache.poi.poifs.crypt.CryptoFunctions.hashPassword(password, alg, fs.getSaltValue(), spin, false);
            return Arrays.equals(want, fs.getHashValue());
        }
        if (fs.isSetReservationPassword()) {
            byte[] stored = fs.getReservationPassword();
            int v = org.apache.poi.poifs.crypt.CryptoFunctions.createXorVerifier1(password);
            return stored.length == 2 && ((stored[0] & 0xff) << 8 | (stored[1] & 0xff)) == v;
        }
        return true;
    }

    /** Sets Excel's password to modify: Excel asks for it, or offers to open the file read-only. */
    static void setEditPassword(Workbook wb, String password) {
        if (!(wb instanceof XSSFWorkbook x)) throw new ActionException("EXCEL.NOT_SUPPORTED", "A password to edit needs an .xlsx workbook", "Save the workbook as .xlsx first.");
        var ct = x.getCTWorkbook();
        var fs = ct.isSetFileSharing() ? ct.getFileSharing() : ct.addNewFileSharing();
        byte[] salt = new byte[16];
        new java.security.SecureRandom().nextBytes(salt);
        int spin = 100_000;
        if (fs.isSetReservationPassword()) fs.unsetReservationPassword();
        fs.setAlgorithmName("SHA-512");
        fs.setSaltValue(salt);
        fs.setSpinCount(spin);
        fs.setHashValue(org.apache.poi.poifs.crypt.CryptoFunctions.hashPassword(password, HashAlgorithm.sha512, salt, spin, false));
    }

    /** Writes a sensitivity label given on Open or Create; with carry_on a failure is logged instead of stopping the run. */
    private static void labelOnOpen(ActionContext ctx, Workbook wb, String label, String site, boolean carryOn) {
        if (label == null || label.isBlank()) return;
        try {
            if (!(wb instanceof XSSFWorkbook x)) throw new ActionException("EXCEL.XLSX_ONLY", "Sensitivity labels are only supported for .xlsx workbooks", "Save the workbook as .xlsx first.");
            Msip.write(x.getProperties().getCustomProperties(), label, site, null, "Standard", "EXCEL");
        } catch (ActionException e) {
            if (!carryOn) throw e;
            ctx.warn("The sensitivity label was not set: " + e.getMessage());
        }
    }

    private static final String D_EDIT_PW = "Password to modify the file (Excel's write access password); a wrong one stops the step. Without it such a file still opens.";
    private static final String D_LABEL = "Sensitivity label id (a GUID) to put on the workbook; it may come from the vault.";
    private static final String D_LABEL_SITE = "Microsoft 365 tenant id (a GUID) the label belongs to.";
    private static final String D_LABEL_CARRY_ON = "When the label cannot be set, log a warning and go on instead of stopping.";
    static final String D_SHARE = "Agents this one runs may use it.";

    @Action(id = "open", name = "Open workbook", category = "Workbook", capabilities = {"filesystem", "network"},
            description = "Open an .xlsx or .xls workbook (a local path, onedrive:path or a pasted SharePoint or OneDrive link), or a .csv or .txt file (one sheet, saved back as text), or create a new one, as a named session; can open encrypted files, open read-only and skip hidden sheets.",
            panel = "path, header, [Open a named sheet: sheet], read_only, [The file has a password: password], [The file has a password to edit: edit_password], skip_hidden_sheets, [Set a sensitivity label: sensitivity_label, label_site_id, continue_if_label_fails], [The file is on OneDrive or SharePoint: access_token, drive] | create, session, share, graph_url")
    public Map<String, Object> open(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Workbook path.") String path,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Session name used by later steps.") String session,
            @Input(name = "create", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Create the workbook when it does not exist.") boolean create,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet to make active after opening; the sheet saved as active when empty.") String sheet,
            @Input(name = "read_only", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Open for reading only: save over the opened file is refused, save_as to another file still works.") boolean readOnly,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false,
                    description = "Password of an encrypted workbook; save keeps the file encrypted with the same password.") Object password,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, defaultValue = "true",
                    description = "Whether sheets start with a row of column names; used by get_all_cells, get_range, filter and sort_range when their header input is empty.") boolean header,
            @Input(name = "access_token", type = OoaType.CREDENTIAL, required = false,
                    description = "For a path starting onedrive: (onedrive:Reports/sales.xlsx): a Microsoft Graph access token from the vault. The workbook is downloaded, and save and close with save upload it back.") Object accessToken,
            @Input(name = "drive", type = OoaType.STRING, required = false, defaultValue = "\"me/drive\"",
                    description = "For onedrive: paths: me/drive (the signed-in user's OneDrive), sites/{site-id}/drive (a SharePoint library) or drives/{drive-id}.") String drive,
            @Input(name = "graph_url", type = OoaType.STRING, required = false, defaultValue = "\"https://graph.microsoft.com/v1.0\"",
                    description = "Microsoft Graph address (national clouds, tests).") String graphUrl,
            @Input(name = "edit_password", type = OoaType.CREDENTIAL, required = false, description = D_EDIT_PW) Object editPassword,
            @Input(name = "skip_hidden_sheets", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Leave hidden sheets out: sheet lists, counts and positions only see visible sheets, and later steps cannot use a hidden sheet.") boolean skipHidden,
            @Input(name = "sensitivity_label", type = OoaType.STRING, required = false, acceptsCredential = true, description = D_LABEL) String label,
            @Input(name = "label_site_id", type = OoaType.STRING, required = false, visibleWhen = "sensitivity_label!=", description = D_LABEL_SITE) String labelSite,
            @Input(name = "continue_if_label_fails", type = OoaType.BOOLEAN, required = false, defaultValue = "false", visibleWhen = "sensitivity_label!=", description = D_LABEL_CARRY_ON) boolean labelCarryOn,
            @Input(name = "share", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = D_SHARE) boolean share) {
        String graph = graphUrl == null || graphUrl.isBlank() ? "https://graph.microsoft.com/v1.0" : graphUrl;
        if (shareUrl(path)) {
            if (accessToken == null) throw new ActionException("EXCEL.NO_TOKEN", "A SharePoint or OneDrive link needs access_token", "Pick the Microsoft Graph token from the vault.");
            String[] where = resolveShareUrl(ctx, accessToken, path, graph);
            drive = where[0];
            path = CLOUD + where[1];
        }
        String cloud = cloudPath(path);
        if (cloud != null) {
            if (accessToken == null) throw new ActionException("EXCEL.NO_TOKEN", "A onedrive: path needs access_token", "Pick the Microsoft Graph token from the vault.");
            String local = ".cloud/" + Path.of(cloud).getFileName();
            if (create) {
                try { new com.oneofficeautomation.packages.Microsoft365Package().download(ctx, accessToken, cloud, local, true, drive, graph); }
                catch (RuntimeException notThere) { try { Files.deleteIfExists(ctx.resolvePath(local)); } catch (IOException ignored) { } }   // created on the first save
            } else new com.oneofficeautomation.packages.Microsoft365Package().download(ctx, accessToken, cloud, local, true, drive, graph);
            path = local;
        }
        Path p = ctx.resolvePath(path);
        String pw = OfficeCrypto.secret(password);
        Workbook wb;
        Character csv = null;
        if (isCsv(p) && Files.exists(p)) {   // G3: a CSV or text file opens as a workbook of one sheet
            String text = readCsvText(p);
            csv = guessDelimiter(text);
            wb = csvWorkbook(text, csv, stem(p));
        }
        else if (isCsv(p) && create) { wb = new XSSFWorkbook(); wb.createSheet(stem(p)); csv = ','; }
        else if (Files.exists(p)) wb = load(p, pw);
        else if (create) {
            wb = new XSSFWorkbook();
            wb.createSheet("Sheet1");
        } else throw new ActionException("EXCEL.NOT_FOUND", "Workbook not found: " + p, "Set create to true or fix the path.");
        String edit = OfficeCrypto.secret(editPassword);
        if (edit != null && hasEditPassword(wb) && !editPasswordMatches(wb, edit)) {
            try { wb.close(); } catch (IOException ignored) { }
            throw new ActionException("EXCEL.WRONG_EDIT_PASSWORD", "The password to edit " + p.getFileName() + " is wrong", "Check the password stored in the credential vault, or open the file read-only without it.");
        }
        WorkbookSession s = new WorkbookSession(p, wb);
        s.csvDelimiter = csv;
        s.readOnly = readOnly;
        s.password = pw;
        s.header = header;
        s.skipHidden = skipHidden;
        if (cloud != null) { s.cloudPath = cloud; s.cloudToken = accessToken; s.cloudDrive = drive; s.cloudBase = graph; }
        try {
            if (sheet != null && !sheet.isBlank()) activate(s, s.wb.getSheetIndex(sheet(s, sheet)));
            else if (skipHidden && hidden(s, s.wb.getActiveSheetIndex()))
                for (int i = 0; i < s.wb.getNumberOfSheets(); i++) if (!hidden(s, i)) { activate(s, i); break; }
            labelOnOpen(ctx, wb, label, labelSite, labelCarryOn);
        } catch (ActionException e) { try { wb.close(); } catch (IOException ignored) { } throw e; }
        Object old = ctx.sessions().put(session, s);
        if (old instanceof AutoCloseable c && old != s) try { c.close(); } catch (Exception ignored) { }
        if (share) ctx.shareSession(session);
        return Map.of();
    }

    public Map<String, Object> createWorkbook(ActionContext ctx, String path, String sheet, boolean overwrite, String session) {
        return createWorkbook(ctx, path, sheet, overwrite, session, null);
    }

    public Map<String, Object> createWorkbook(ActionContext ctx, String path, String sheet, boolean overwrite, String session, Object password) {
        return createWorkbook(ctx, path, sheet, overwrite, session, password, null, null, null, false, false);
    }

    @Action(id = "create_workbook", name = "Create workbook", category = "Workbook", capabilities = "filesystem",
            description = "Create a new empty .xlsx file on disk with one named sheet and open it as a session; optionally with a password to open, a password to edit and a sensitivity label.",
            panel = "path, overwrite, sheet, [Require a password to open the file: password], [Require a password to edit the file: edit_password], [Set a sensitivity label: sensitivity_label, label_site_id, continue_if_label_fails] | session, share")
    public Map<String, Object> createWorkbook(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Path of the new workbook.") String path,
            @Input(name = "sheet", type = OoaType.STRING, required = false, defaultValue = "\"Sheet1\"", description = "Name of the first worksheet.") String sheet,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Replace a file that already exists at the path.") boolean overwrite,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Session name used by later steps.") String session,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false,
                    description = "Encrypt the file with this password; later saves keep it encrypted.") Object password,
            @Input(name = "edit_password", type = OoaType.CREDENTIAL, required = false,
                    description = "Password to modify: Excel asks for it, or offers to open the file read-only.") Object editPassword,
            @Input(name = "sensitivity_label", type = OoaType.STRING, required = false, acceptsCredential = true, description = D_LABEL) String label,
            @Input(name = "label_site_id", type = OoaType.STRING, required = false, visibleWhen = "sensitivity_label!=", description = D_LABEL_SITE) String labelSite,
            @Input(name = "continue_if_label_fails", type = OoaType.BOOLEAN, required = false, defaultValue = "false", visibleWhen = "sensitivity_label!=", description = D_LABEL_CARRY_ON) boolean labelCarryOn,
            @Input(name = "share", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = D_SHARE) boolean share) {
        Path p = ctx.resolvePath(path);
        if (Files.exists(p) && !overwrite) throw new ActionException("EXCEL.EXISTS", "A file already exists at " + p, "Set overwrite to true or use open to edit it.");
        XSSFWorkbook wb = new XSSFWorkbook();
        try { wb.createSheet(sheetName(sheet == null || sheet.isBlank() ? "Sheet1" : sheet)); }
        catch (IllegalArgumentException e) { throw new ActionException("EXCEL.BAD_SHEET_NAME", e.getMessage(), "Sheet names are at most 31 characters and cannot contain : \\ / ? * [ ]."); }
        String edit = OfficeCrypto.secret(editPassword);
        if (edit != null) setEditPassword(wb, edit);
        labelOnOpen(ctx, wb, label, labelSite, labelCarryOn);
        WorkbookSession s = new WorkbookSession(p, wb);
        s.password = OfficeCrypto.secret(password);
        writeFile(s, p, s.password);
        Object old = ctx.sessions().put(session, s);
        if (old instanceof AutoCloseable c) try { c.close(); } catch (Exception ignored) { }
        if (share) ctx.shareSession(session);
        return Map.of();
    }

    private static Workbook load(Path p, String password) {
        try (InputStream in = Files.newInputStream(p)) { return WorkbookFactory.create(in, password); }
        catch (org.apache.poi.EncryptedDocumentException e) {
            if (password == null) throw new ActionException("EXCEL.PASSWORD_REQUIRED", "The workbook " + p.getFileName() + " is password-protected", "Set the password input from the credential vault.");
            throw new ActionException("EXCEL.WRONG_PASSWORD", "The password for " + p.getFileName() + " is wrong", "Check the password stored in the credential vault.");
        } catch (IOException | RuntimeException e) {
            throw new ActionException("EXCEL.OPEN_FAILED", OfficeFile.cannotOpen("", p, e, OfficeFile.WORKBOOK), "Close the file in Excel and check it is a valid workbook.", true);
        }
    }

    /** Writes the workbook atomically, encrypted when a password is given (xlsx only). */
    /**
     * Works out every formula it can, so the saved file holds up-to-date results for other tools and bots, and marks the
     * workbook so Excel recalculates when it opens it (command review E1, 11 Nov 2026). A formula that cannot be worked
     * out here (a function POI does not know, a link to another file) keeps its stored result; the count comes back.
     */
    static int recalculate(Workbook wb) {
        FormulaEvaluator ev = wb.getCreationHelper().createFormulaEvaluator();
        int failed = 0;
        for (Sheet sh : wb) for (Row r : sh) for (Cell c : r)
            if (c.getCellType() == CellType.FORMULA) {
                try { ev.evaluateFormulaCell(c); } catch (RuntimeException e) { failed++; }
            }
        wb.setForceFormulaRecalculation(true);
        return failed;
    }

    static boolean isCsv(Path p) { String n = p.getFileName().toString().toLowerCase(Locale.ROOT); return n.endsWith(".csv") || n.endsWith(".txt"); }

    static String stem(Path p) {
        String n = p.getFileName().toString();
        int i = n.lastIndexOf('.');
        String st = (i > 0 ? n.substring(0, i) : n).replaceAll("[\\[\\]*?:/\\\\]", "_");
        return st.isBlank() ? "Sheet1" : st.length() > 31 ? st.substring(0, 31) : st;
    }

    /** The file's text: UTF-8 (a leading byte-order mark dropped), or Windows-1252 when it is not UTF-8. */
    static String readCsvText(Path p) {
        String text;
        try {
            byte[] b = Files.readAllBytes(p);
            try { text = java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString(); }
            catch (java.nio.charset.CharacterCodingException e) { text = new String(b, java.nio.charset.Charset.forName("windows-1252")); }
        } catch (IOException e) {
            throw new ActionException("EXCEL.OPEN_FAILED", "Cannot read " + p + ": " + e.getMessage(), "Check that the file is there and not locked.");
        }
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    /** The delimiter of a CSV text: the one of comma, semicolon, tab and | that appears most in its first line (comma when none). */
    static char guessDelimiter(String text) {
        String first = text.lines().findFirst().orElse("");
        char best = ','; long most = 0;
        for (char d : new char[]{',', ';', '\t', '|'}) {
            long n = first.chars().filter(c -> c == d).count();
            if (n > most) { most = n; best = d; }
        }
        return best;
    }

    /** A workbook of one sheet holding the CSV's rows as text; quoted fields may hold the delimiter, quotes and line breaks. */
    static Workbook csvWorkbook(String text, char d, String sheetName) {
        XSSFWorkbook wb = new XSSFWorkbook();
        Sheet sh = wb.createSheet(sheetName);
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        int r = 0;
        for (int i = 0; i <= text.length(); i++) {
            boolean end = i == text.length();
            char ch = end ? '\n' : text.charAt(i);
            if (quoted && !end) {
                if (ch == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else if (ch == '"') quoted = false;
                else cell.append(ch);
                continue;
            }
            if (ch == '"' && cell.length() == 0) { quoted = true; continue; }
            if (ch == d) { row.add(cell.toString()); cell.setLength(0); continue; }
            if (ch == '\r') continue;
            if (ch == '\n') {
                row.add(cell.toString()); cell.setLength(0);
                if (!(end && row.size() == 1 && row.get(0).isEmpty())) {
                    Row out = sh.createRow(r++);
                    for (int c = 0; c < row.size(); c++) if (!row.get(c).isEmpty()) out.createCell(c).setCellValue(row.get(c));
                }
                row = new ArrayList<>();
                continue;
            }
            cell.append(ch);
        }
        return wb;
    }

    /** One sheet written as CSV text (UTF-8) with the delimiter, the values as they read; fields that need it are quoted. */
    static void writeCsv(WorkbookSession s, Sheet sh, Path target, char d) throws IOException {
        FormulaEvaluator ev = evaluator(s);
        StringBuilder sb = new StringBuilder();
        int width = lastCol(sh) + 1;
        for (int r = 0; r <= sh.getLastRowNum(); r++) {
            Row row = sh.getRow(r);
            for (int c = 0; c < width; c++) {
                if (c > 0) sb.append(d);
                Object v = row == null ? null : read(row.getCell(c), ev);
                String t = v == null ? "" : Values.text(v);
                boolean quote = t.indexOf(d) >= 0 || t.indexOf('"') >= 0 || t.indexOf('\r') >= 0 || t.indexOf('\n') >= 0 || t.startsWith(" ") || t.endsWith(" ");
                sb.append(quote ? "\"" + t.replace("\"", "\"\"") + "\"" : t);
            }
            sb.append("\r\n");
        }
        Files.writeString(target, sb.toString(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void writeFile(WorkbookSession s, Path target, String password) {
        if (s.csvDelimiter != null && isCsv(target)) {   // G3: a workbook opened from CSV is saved back as CSV (its first sheet)
            try { writeCsv(s, s.wb.getSheetAt(0), target, s.csvDelimiter); }
            catch (IOException e) { throw new ActionException("EXCEL.SAVE_FAILED", "Cannot save " + target + ": " + e.getMessage(), "Close the file if it is open in another program."); }
            return;
        }
        s.unevaluated = recalculate(s.wb);
        try {
            if (password != null && !(s.wb instanceof XSSFWorkbook)) {  // .xls files use the legacy RC4 encryption
                org.apache.poi.hssf.record.crypto.Biff8EncryptionKey.setCurrentUserPassword(password);
                try { OfficeCrypto.write(target, OfficeCrypto.bytes(s.wb::write), null); }
                finally { org.apache.poi.hssf.record.crypto.Biff8EncryptionKey.setCurrentUserPassword(null); }
                return;
            }
            OfficeCrypto.write(target, OfficeCrypto.bytes(s.wb::write), password);
        } catch (IOException e) {
            throw new ActionException("EXCEL.SAVE_FAILED", "Cannot save " + target + ": " + e.getMessage(), "Close the file if it is open in Excel.", true);
        }
    }

    /** The cell made active by go_to_cell or select_range, or the sheet's saved active cell; A1 when none. */
    private static String activeCell(Sheet sh) {
        CellAddress a = sh.getActiveCell();
        return a == null ? "A1" : a.formatAsString();
    }

    private static String cellOrActive(Sheet sh, String address) {
        return address == null || address.isBlank() ? activeCell(sh) : address;
    }

    /** Cell content as a value, or as the text Excel would display (number formats applied). */
    private static Object read(Cell c, FormulaEvaluator ev, String readAs, DataFormatter fmt) {
        if (!"text".equalsIgnoreCase(readAs)) return read(c, ev);
        return c == null ? null : fmt.formatCellValue(c, ev);
    }

    public Map<String, Object> getCell(ActionContext ctx, String address, String sheet, String session) {
        return getCell(ctx, address, sheet, session, "value");
    }

    @Action(id = "get_cell", name = "Get cell", category = "Cells", idempotent = true,
            description = "Read one cell, or the active cell; formulas return their calculated value, or the text as Excel displays it.",
            panel = "(Cell: The active cell = / A specific cell = cell), read_as | sheet, session")
    @Output(name = "value", description = "Cell value.")
    public Map<String, Object> getCell(ActionContext ctx,
            @Input(name = "cell", type = OoaType.STRING, required = false, pattern = CELL, example = "B2", description = "Cell address; the active cell (set by go_to_cell) when empty.") String address,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "read_as", type = OoaType.STRING, required = false, defaultValue = "\"value\"", enumValues = {"value", "text"},
                    description = "value returns numbers, dates and booleans as such; text returns what Excel displays, with number formats applied.") String readAs) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("value", read(cell(sh, cellOrActive(sh, address), false), evaluator(s), readAs, new DataFormatter()));
        return out;
    }

    @Action(id = "set_cell", name = "Set cell", category = "Cells", description = "Write a value to one cell, or to the active cell.",
            panel = "(Cell: The active cell = / A specific cell = cell), value | sheet, session")
    public Map<String, Object> setCell(ActionContext ctx,
            @Input(name = "cell", type = OoaType.STRING, required = false, pattern = CELL, example = "B2", description = "Cell address; the active cell (set by go_to_cell) when empty.") String address,
            @Input(name = "value", required = false, description = "Value to write; empty clears the cell.") Object value,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        write(s, cell(sh, cellOrActive(sh, address), true), value);
        return Map.of();
    }

    @Action(id = "set_formula", name = "Set formula", category = "Cells", description = "Put a formula in a cell, or in the active cell, e.g. SUM(C2:C10).",
            panel = "(Cell: The active cell = / A specific cell = cell), formula | sheet, session")
    public Map<String, Object> setFormula(ActionContext ctx,
            @Input(name = "cell", type = OoaType.STRING, required = false, pattern = CELL, example = "C11", description = "Cell address; the active cell (set by go_to_cell) when empty.") String address,
            @Input(name = "formula", type = OoaType.STRING, example = "SUM(C2:C10)", description = "Formula, with or without a leading =.") String formula,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        String f = formula.startsWith("=") ? formula.substring(1) : formula;
        if (s.wb instanceof XSSFWorkbook x) f = WorkbookLinks.withStoredNames(x, f);   // RU-048: [Prices 2025.xlsx] as typed
        try { cell(sh, cellOrActive(sh, address), true).setCellFormula(f); }
        catch (IllegalStateException e) {
            // RU-047: a formula naming another workbook needs that workbook linked first
            if (String.valueOf(e.getMessage()).startsWith("Book not linked"))
                throw new ActionException("EXCEL.NOT_LINKED", "The formula refers to another workbook that this workbook has no link to: " + e.getMessage().replaceFirst("^Book not linked for filename ", ""),
                        "Add a Link another workbook step (add_link) with that workbook's name before this step.");
            throw new ActionException("EXCEL.BAD_FORMULA", "Invalid formula '" + formula + "': " + e.getMessage(), "Check the formula syntax.");
        }
        catch (RuntimeException e) { throw new ActionException("EXCEL.BAD_FORMULA", "Invalid formula '" + formula + "': " + e.getMessage(), "Check the formula syntax."); }
        return Map.of();
    }

    private static Map<String, Object> toTable(List<List<Object>> grid, boolean header) { return toTable(grid, header, false); }

    private static Map<String, Object> toTable(List<List<Object>> grid, boolean header, boolean keepBlankRows) {
        if (keepBlankRows) {  // only drop trailing empty rows
            while (!grid.isEmpty() && grid.get(grid.size() - 1).stream().allMatch(v -> v == null || "".equals(v))) grid.remove(grid.size() - 1);
        } else grid.removeIf(r -> r.stream().allMatch(v -> v == null || "".equals(v)));
        int width = grid.stream().mapToInt(List::size).max().orElse(0);
        List<String> cols = new ArrayList<>();
        if (header && !grid.isEmpty()) for (Object h : grid.remove(0)) cols.add(h == null ? "" : Values.text(h));
        for (int i = 0; i < cols.size(); i++) if (cols.get(i).isEmpty()) cols.set(i, "Column" + (i + 1));
        while (cols.size() < width) cols.add("Column" + (cols.size() + 1));
        List<Object> rows = new ArrayList<>();
        for (List<Object> r : grid) { List<Object> row = new ArrayList<>(r); while (row.size() < cols.size()) row.add(null); rows.add(row); }
        return Values.table(cols, rows);
    }

    public Map<String, Object> getAllCells(ActionContext ctx, String sheet, boolean header, String session) {
        return getAllCells(ctx, sheet, (Boolean) header, session, "value", true, false);
    }

    private static final String D_HEADER = "First row holds column names; the workbook's open setting (true by default) when empty.";
    private static final String D_READ_AS = "value returns numbers, dates and booleans as such; text returns what Excel displays, with number formats applied.";
    private static final String D_FROM_ROW = "Only from this sheet row number on (the header row, when there is one, still gives the column names); from the first row when empty.";
    private static final String D_TO_ROW = "Only up to this sheet row number, included; to the last used row when empty.";

    public Iterable<Object> rows(ActionContext ctx, String sheet, String range, Boolean header, String session, String readAs, boolean includeHidden) {
        return rows(ctx, sheet, range, header, session, readAs, includeHidden, null, null);
    }

    public Map<String, Object> getAllCells(ActionContext ctx, String sheet, Boolean header, String session, String readAs, boolean includeHidden, boolean keepBlankRows) {
        return getAllCells(ctx, sheet, header, session, readAs, includeHidden, keepBlankRows, null, null);
    }

    @LoopIterator(id = "rows", name = "Each row in a worksheet",
            description = "Yield each row of a sheet (or of a range) of an open workbook as a record keyed by the header names (Column1, Column2 ... without a header).")
    public Iterable<Object> rows(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "range", type = OoaType.STRING, required = false, description = "Only this range, e.g. A1:D50; the used area when empty.") String range,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, description = D_HEADER) Boolean header,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "read_as", type = OoaType.STRING, required = false, defaultValue = "\"value\"", enumValues = {"value", "text"}, description = D_READ_AS) String readAs,
            @Input(name = "include_hidden", type = OoaType.BOOLEAN, required = false, defaultValue = "true", visibleWhen = "range=",
                    description = "Include hidden rows; false skips rows hidden by a filter.") boolean includeHidden,
            @Input(name = "from_row", type = OoaType.NUMBER, required = false, min = 1, visibleWhen = "range=", description = D_FROM_ROW) Integer fromRow,
            @Input(name = "to_row", type = OoaType.NUMBER, required = false, min = 1, visibleWhen = "range=", description = D_TO_ROW) Integer toRow) {
        Map<String, Object> t = range == null || range.isBlank()
                ? getAllCells(ctx, sheet, header, session, readAs, includeHidden, false, fromRow, toRow)
                : getRange(ctx, range, header, sheet, session, readAs);
        @SuppressWarnings("unchecked") Map<String, Object> table = (Map<String, Object>) t.get("table");
        @SuppressWarnings("unchecked") List<String> cols = (List<String>) table.get("columns");
        List<Object> out = new ArrayList<>();
        for (Object r : (List<?>) table.get("rows")) {
            List<?> row = (List<?>) r;
            Map<String, Object> rec = new LinkedHashMap<>();
            for (int i = 0; i < cols.size(); i++) rec.put(cols.get(i), i < row.size() ? row.get(i) : null);
            out.add(rec);
        }
        return out;
    }

    @Action(id = "get_all_cells", name = "Get all cells", category = "Cells", idempotent = true,
            description = "Read the used area of a sheet, or only rows N to M of it, as a table; the first row can be the column names.",
            panel = "(Worksheet: The active sheet = / A named sheet = sheet), header, (Rows: All rows = / Rows from-to = from_row, to_row), read_as | include_hidden, keep_blank_rows, session")
    @Output(name = "table", type = OoaType.TABLE, description = "Sheet content.")
    @Output(name = "row_count", type = OoaType.NUMBER, description = "Number of data rows.")
    public Map<String, Object> getAllCells(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, description = D_HEADER) Boolean header,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "read_as", type = OoaType.STRING, required = false, defaultValue = "\"value\"", enumValues = {"value", "text"}, description = D_READ_AS) String readAs,
            @Input(name = "include_hidden", type = OoaType.BOOLEAN, required = false, defaultValue = "true",
                    description = "Include hidden rows and columns; false returns only what is visible, as after a filter in Excel.") boolean includeHidden,
            @Input(name = "keep_blank_rows", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Keep empty rows inside the data as rows of empty values instead of dropping them.") boolean keepBlankRows,
            @Input(name = "from_row", type = OoaType.NUMBER, required = false, min = 1, description = D_FROM_ROW) Integer fromRow,
            @Input(name = "to_row", type = OoaType.NUMBER, required = false, min = 1, description = D_TO_ROW) Integer toRow) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        FormulaEvaluator ev = evaluator(s);
        DataFormatter fmt = new DataFormatter();
        int width = lastCol(sh) + 1;
        boolean hdr = header == null ? s.header : header;
        if (fromRow != null && toRow != null && toRow < fromRow)
            throw new ActionException("EXCEL.BAD_ROW", "Row " + toRow + " comes before row " + fromRow, "Give from_row first and to_row at or after it.");
        int headRow = -1;   // with a header and rows from-to, the header row is the first non-empty row of the sheet
        if (hdr && (fromRow != null || toRow != null)) for (Row row : sh) if (!blankRow(row)) { headRow = row.getRowNum(); break; }
        List<List<Object>> grid = new ArrayList<>();
        for (int r = sh.getFirstRowNum(); r >= 0 && r <= sh.getLastRowNum(); r++) {
            Row row = sh.getRow(r);
            if (r != headRow && ((fromRow != null && r + 1 < fromRow) || (toRow != null && r + 1 > toRow))) continue;
            if (!includeHidden && row != null && row.getZeroHeight()) continue;
            List<Object> vals = new ArrayList<>();
            int last = row == null ? 0 : keepBlankRows ? width : Math.max(0, row.getLastCellNum());
            for (int c = 0; c < last; c++) {
                if (!includeHidden && sh.isColumnHidden(c)) continue;
                vals.add(read(row.getCell(c), ev, readAs, fmt));
            }
            grid.add(vals);
        }
        // RU-052: columns after the last one with a value in any row (blank cells left by formatting or clearing) are
        // not columns of data; a blank cell inside the data keeps its place, so ColumnN names stay the same
        int used = 0;
        for (List<Object> r : grid) for (int i = r.size() - 1; i >= used; i--) if (r.get(i) != null && !"".equals(r.get(i))) { used = i + 1; break; }
        for (List<Object> r : grid) while (r.size() > used) r.remove(r.size() - 1);
        Map<String, Object> t = toTable(grid, hdr, keepBlankRows);
        return Map.of("table", t, "row_count", BigDecimal.valueOf(((List<?>) t.get("rows")).size()));
    }

    public Map<String, Object> getRange(ActionContext ctx, String range, boolean header, String sheet, String session) {
        return getRange(ctx, range, (Boolean) header, sheet, session, "value");
    }

    @Action(id = "get_range", name = "Get range", category = "Cells", idempotent = true, description = "Read a rectangular range such as A1:D20 as a table.",
            panel = "range, header, read_as | sheet, session")
    @Output(name = "table", type = OoaType.TABLE, description = "Range content.")
    public Map<String, Object> getRange(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, pattern = "^[A-Za-z]{1,3}[1-9][0-9]*:[A-Za-z]{1,3}[1-9][0-9]*$", example = "A1:D20", description = "Range address.") String range,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, description = D_HEADER) Boolean header,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "read_as", type = OoaType.STRING, required = false, defaultValue = "\"value\"", enumValues = {"value", "text"}, description = D_READ_AS) String readAs) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        FormulaEvaluator ev = evaluator(s);
        DataFormatter fmt = new DataFormatter();
        AreaReference area = new AreaReference(range.toUpperCase(Locale.ROOT), s.wb.getSpreadsheetVersion());
        CellReference a = area.getFirstCell(), b = area.getLastCell();
        List<List<Object>> grid = new ArrayList<>();
        for (int r = a.getRow(); r <= b.getRow(); r++) {
            Row row = sh.getRow(r);
            List<Object> vals = new ArrayList<>();
            for (int c = a.getCol(); c <= b.getCol(); c++) vals.add(row == null ? null : read(row.getCell(c), ev, readAs, fmt));
            grid.add(vals);
        }
        return Map.of("table", toTable(grid, header == null ? s.header : header));
    }

    @Action(id = "write_table", name = "Write from Data Table", category = "Cells", description = "Write a table (with column names) starting at a cell.",
            panel = "table, (Worksheet: The active sheet = / A named sheet = sheet), start_cell, include_header | session")
    public Map<String, Object> writeTable(ActionContext ctx,
            @Input(name = "table", type = OoaType.TABLE, description = "Table to write.") Map<String, Object> table,
            @Input(name = "start_cell", type = OoaType.STRING, required = false, defaultValue = "\"A1\"", pattern = CELL, description = "Top-left cell.") String start,
            @Input(name = "include_header", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Write column names first.") boolean includeHeader,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        CellReference ref = new CellReference(start.toUpperCase(Locale.ROOT));
        List<List<Object>> lines = new ArrayList<>();
        if (includeHeader) lines.add(new ArrayList<>((List<?>) table.get("columns")));
        for (Object r : (List<?>) table.get("rows")) lines.add(new ArrayList<>((List<?>) r));
        for (int i = 0; i < lines.size(); i++) {
            Row row = sh.getRow(ref.getRow() + i);
            if (row == null) row = sh.createRow(ref.getRow() + i);
            for (int j = 0; j < lines.get(i).size(); j++) write(s, row.createCell(ref.getCol() + j), lines.get(i).get(j));
        }
        return Map.of();
    }

    public Map<String, Object> find(ActionContext ctx, String text, boolean matchCase, String sheet, String session) {
        return find(ctx, text, matchCase, sheet, session, null, false, "values", "rows", "top", null);
    }

    @Action(id = "find", name = "Find", category = "Cells", idempotent = true,
            description = "Find cells whose content contains (or equals) a text, in the whole sheet or a range; returns their addresses in search order.",
            panel = "range, text, search_by, match_case, whole_cell | start_from, start_cell, look_in, sheet, session")
    @Output(name = "cells", type = OoaType.LIST, description = "Addresses such as B7.")
    @Output(name = "first_cell", type = OoaType.STRING, description = "Address of the first match; empty when nothing matched.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of matching cells.")
    public Map<String, Object> find(ActionContext ctx,
            @Input(name = "text", type = OoaType.STRING, description = "Text to look for.") String text,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Match upper/lower case exactly.") boolean matchCase,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, description = "Only search this range, e.g. A1:D20; the whole sheet when empty.") String range,
            @Input(name = "whole_cell", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Only match when the whole cell content equals the text.") boolean wholeCell,
            @Input(name = "look_in", type = OoaType.STRING, required = false, defaultValue = "\"values\"", enumValues = {"values", "formulas"},
                    description = "values searches the calculated results; formulas searches the formula text of formula cells and the value of the others.") String lookIn,
            @Input(name = "search_by", type = OoaType.STRING, required = false, defaultValue = "\"rows\"", enumValues = {"rows", "columns"},
                    description = "Order of the results: rows goes across each row first, columns goes down each column first.") String searchBy,
            @Input(name = "start_from", type = OoaType.STRING, required = false, defaultValue = "\"top\"", enumValues = {"top", "active_cell", "cell", "end"},
                    description = "Where the search starts: the top of the sheet, the active cell, a given cell (start_cell), or the end (searching backwards); it goes round to the start, as Excel does.") String startFrom,
            @Input(name = "start_cell", type = OoaType.STRING, required = false, visibleWhen = "start_from=cell", example = "C10", description = "The cell the search starts at.") String startCell) {
        WorkbookSession s = session(ctx, session);
        FormulaEvaluator ev = evaluator(s);
        AreaReference a = range == null || range.isBlank() ? null : area(s, range);
        boolean formulas = "formulas".equalsIgnoreCase(lookIn);
        String needle = matchCase ? text : text.toLowerCase(Locale.ROOT);
        List<Cell> found = new ArrayList<>();
        for (Row row : sheet(s, sheet)) for (Cell c : row) {
            if (a != null && !inArea(a, c)) continue;
            Object v = formulas && c.getCellType() == CellType.FORMULA ? "=" + c.getCellFormula() : read(c, ev);
            if (v == null) continue;
            String hay = matchCase ? Values.text(v) : Values.text(v).toLowerCase(Locale.ROOT);
            if (wholeCell ? hay.equals(needle) : hay.contains(needle)) found.add(c);
        }
        if ("columns".equalsIgnoreCase(searchBy))
            found.sort(Comparator.comparingInt(Cell::getColumnIndex).thenComparingInt(Cell::getRowIndex));
        found = fromStart(found, sheet(s, sheet), startFrom, startCell, "columns".equalsIgnoreCase(searchBy));
        List<Object> hits = new ArrayList<>();
        for (Cell c : found) hits.add(addr(c.getRowIndex(), c.getColumnIndex()));
        return out("cells", hits, "first_cell", hits.isEmpty() ? "" : hits.get(0), "count", n(hits.size()));
    }

    public Map<String, Object> getSheetNames(ActionContext ctx, String session) { return getSheetNames(ctx, session, true); }

    @Action(id = "get_sheet_names", name = "Get sheet names", category = "Sheets", idempotent = true, description = "List the worksheet names, optionally leaving out hidden sheets.",
            panel = "session | include_hidden")
    @Output(name = "names", type = OoaType.LIST, description = "Sheet names in order.")
    public Map<String, Object> getSheetNames(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "include_hidden", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Include hidden sheets in the list.") boolean includeHidden) {
        WorkbookSession s = session(ctx, session);
        List<Object> names = new ArrayList<>();
        for (int i = 0; i < s.wb.getNumberOfSheets(); i++)
            if ((includeHidden && !s.skipHidden) || !hidden(s, i)) names.add(s.wb.getSheetName(i));
        return Map.of("names", names);
    }

    public Map<String, Object> addSheet(ActionContext ctx, String name, boolean replace, String session) { return addSheet(ctx, name, replace, session, null, false); }

    @Action(id = "add_sheet", name = "Create worksheet", category = "Sheets",
            description = "Create a worksheet at the end or at a position; when a sheet of that name exists the step stops, unless 'replace' is ticked, which deletes that sheet and everything on it first.",
            panel = "name, position, activate | replace, session")
    @Output(name = "name", type = OoaType.STRING, description = "Name of the new worksheet.")
    public Map<String, Object> addSheet(ActionContext ctx,
            @Input(name = "name", type = OoaType.STRING, required = false, description = "Worksheet name; the next free SheetN name when empty.") String name,
            @Input(name = "replace", type = OoaType.BOOLEAN, required = false, defaultValue = "true", newStepDefault = "false", tone = "danger",
                    description = "When a sheet with this name exists, delete it with all its content and create an empty one; when off, the step stops with an error instead (the default for new steps).") boolean replace,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "position", type = OoaType.NUMBER, required = false, min = 1, description = "1-based position among the sheets; at the end when empty.") Integer position,
            @Input(name = "activate", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Make the new sheet the active one.") boolean activate) {
        WorkbookSession s = session(ctx, session);
        if (name == null || name.isBlank()) {
            int k = s.wb.getNumberOfSheets() + 1;
            while (s.wb.getSheetIndex("Sheet" + k) >= 0) k++;
            name = "Sheet" + k;
        }
        int idx = s.wb.getSheetIndex(name);
        if (idx >= 0) {
            if (!replace) throw new ActionException("EXCEL.SHEET_EXISTS", "Sheet '" + name + "' already exists", "Choose another name, or tick replace to delete that sheet and its content first.");
            ctx.warn("Sheet '" + name + "' existed and was deleted with its content (replace is on)");
            s.wb.removeSheetAt(idx);
        }
        try { s.wb.createSheet(sheetName(name)); }
        catch (IllegalArgumentException e) { throw new ActionException("EXCEL.BAD_SHEET_NAME", e.getMessage(), "Sheet names are at most 31 characters and cannot contain : \\ / ? * [ ]."); }
        if (position != null) {
            int n = s.wb.getNumberOfSheets();
            if (position < 1 || position > n) throw new ActionException("EXCEL.BAD_POSITION", "Position must be between 1 and " + n, "Leave position empty to add at the end.");
            int active = s.wb.getActiveSheetIndex();
            String activeName = s.wb.getSheetName(active);
            s.wb.setSheetOrder(name, position - 1);
            s.wb.setActiveSheet(s.wb.getSheetIndex(activeName));
        }
        if (activate) activate(s, s.wb.getSheetIndex(name));
        return out("name", name);
    }

    /** A sheet chosen by name or by 1-based index; one of the two is needed. */
    private static Sheet sheetByNameOrIndex(WorkbookSession s, String name, Integer index) {
        if (index != null) {
            List<Integer> usable = new ArrayList<>();   // with skip_hidden_sheets the positions count the visible sheets only
            for (int i = 0; i < s.wb.getNumberOfSheets(); i++) if (!s.skipHidden || !hidden(s, i)) usable.add(i);
            int n = usable.size();
            if (index < 1 || index > n) throw new ActionException("EXCEL.NO_SHEET", "There is no sheet number " + index + " (the workbook has " + n + (s.skipHidden ? " visible" : "") + ")", "Use an index from 1 to " + n + ".");
            return s.wb.getSheetAt(usable.get(index - 1));
        }
        if (name == null || name.isBlank()) throw new ActionException("EXCEL.NO_SHEET", "Give a sheet name or index", "Set the sheet name or its 1-based index.");
        return sheet(s, name);
    }

    private static final String D_INDEX = "1-based sheet position, used instead of the name.";

    public Map<String, Object> deleteSheet(ActionContext ctx, String name, String session) { return deleteSheet(ctx, name, session, null); }

    @Action(id = "delete_sheet", name = "Delete worksheet", category = "Sheets", description = "Delete a worksheet chosen by name or position.",
            panel = "(Sheet by: Name = name / Position = index) | session")
    public Map<String, Object> deleteSheet(ActionContext ctx,
            @Input(name = "name", type = OoaType.STRING, required = false, visibleWhen = "index=", description = "Worksheet name.") String name,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "index", type = OoaType.NUMBER, required = false, visibleWhen = "name=", min = 1, description = D_INDEX) Integer index) {
        WorkbookSession s = session(ctx, session);
        int idx = s.wb.getSheetIndex(sheetByNameOrIndex(s, name, index));
        if (s.wb.getNumberOfSheets() == 1) throw new ActionException("EXCEL.LAST_SHEET", "A workbook must keep at least one sheet", "Create another sheet first.");
        s.wb.removeSheetAt(idx);
        return Map.of();
    }

    public Map<String, Object> save(ActionContext ctx, String path, String session) { return save(ctx, path, session, null); }

    @Action(id = "save", name = "Save", category = "Workbook", capabilities = "filesystem",
            description = "Save the workbook, optionally to a new path (Save as); encrypted workbooks stay encrypted.",
            panel = "session | path, password")
    public Map<String, Object> save(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, required = false, description = "Save-as path; the opened file when empty.") String path,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false,
                    description = "Encrypt the saved file with this password; the password the workbook was opened with when empty.") Object password) {
        WorkbookSession s = session(ctx, session);
        Path target = path == null || path.isBlank() ? s.path : ctx.resolvePath(path);
        refuseReadOnly(s, target);
        String pw = OfficeCrypto.secret(password);
        writeFile(s, target, pw != null ? pw : s.password);
        if (s.unevaluated > 0) ctx.warn(s.unevaluated + " formula(s) could not be worked out without Excel; they keep their stored results, and Excel recalculates them when it opens the file");
        uploadBack(ctx, s, target);
        return Map.of();
    }

    /** A workbook opened from OneDrive/SharePoint goes back there when the opened file was written. */
    private static void uploadBack(ActionContext ctx, WorkbookSession s, Path written) {
        if (s.cloudPath == null || !written.toAbsolutePath().normalize().equals(s.path.toAbsolutePath().normalize())) return;
        new com.oneofficeautomation.packages.Microsoft365Package().upload(ctx, s.cloudToken, s.path.toString(), s.cloudPath, "replace", s.cloudDrive, s.cloudBase);
        ctx.info("Saved to OneDrive/SharePoint: " + s.cloudPath);
    }

    private static void refuseReadOnly(WorkbookSession s, Path target) {
        if (s.readOnly && target.toAbsolutePath().normalize().equals(s.path.toAbsolutePath().normalize()))
            throw new ActionException("EXCEL.READ_ONLY", "The workbook was opened read-only", "Use save_as with another path, or open it without read_only.");
    }

    public Map<String, Object> close(ActionContext ctx, String session) { return close(ctx, session, false); }

    public Map<String, Object> close(ActionContext ctx, String session, boolean save) { return close(ctx, session, save, true); }

    @Action(id = "close", name = "Close", category = "Workbook", capabilities = "filesystem", description = "Close the workbook session, saving the changes first when asked.",
            panel = "save, fail_if_read_only | session")
    public Map<String, Object> close(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "save", type = OoaType.BOOLEAN, required = false, defaultValue = "false", newStepDefault = "true", description = "Save the changes to the opened file before closing (on for new steps).") boolean save,
            @Input(name = "fail_if_read_only", type = OoaType.BOOLEAN, required = false, defaultValue = "true", visibleWhen = "save=true",
                    description = "When the workbook was opened read-only, stop with an error instead of saving; false closes it without saving and logs a warning.") boolean failIfReadOnly) {
        session = ctx.sessionNameOrOnly(session, "excel", WorkbookSession.class);
        if (save && ctx.sessions().get(session) instanceof WorkbookSession w) {
            if (w.readOnly && !failIfReadOnly) ctx.warn("The workbook was opened read-only, so it was closed without saving: " + w.path.getFileName());
            else {
                refuseReadOnly(w, w.path);
                writeFile(w, w.path, w.password);
                if (w.unevaluated > 0) ctx.warn(w.unevaluated + " formula(s) could not be worked out without Excel; they keep their stored results, and Excel recalculates them when it opens the file");
                uploadBack(ctx, w, w.path);
            }
        }
        Object s = ctx.sessions().remove(session);
        if (s instanceof WorkbookSession w) try { w.close(); } catch (IOException ignored) { }
        return Map.of();
    }

    // ------------------------------------------------------------------------------------------------
    // Helpers for the extended actions
    // ------------------------------------------------------------------------------------------------

    private static final String RANGE = "^[A-Za-z]{1,3}[1-9][0-9]*(:[A-Za-z]{1,3}[1-9][0-9]*)?$";

    private static XSSFWorkbook xlsx(WorkbookSession s, String what) {
        if (s.wb instanceof XSSFWorkbook x) return x;
        throw new ActionException("EXCEL.XLSX_ONLY", what + " is only supported for .xlsx workbooks", "Save the workbook as .xlsx first (save_as with format xlsx).");
    }

    private static FormulaEvaluator evaluator(WorkbookSession s) { return s.wb.getCreationHelper().createFormulaEvaluator(); }

    private static String addr(int row, int col) { return new CellReference(row, col).formatAsString(false); }

    /** Zero-based column index from letters ("C"), a 1-based number (3) or a numeric string ("3"). */
    static int columnIndex(Object column) {
        if (column == null || Values.text(column).isBlank())
            throw new ActionException("EXCEL.BAD_COLUMN", "No column given", "Give a column letter such as C or a number such as 3.");
        if (column instanceof Number n) return checkCol(n.intValue());
        String t = Values.text(column).trim();
        if (t.matches("\\d+")) return checkCol(Integer.parseInt(t));
        if (!t.matches("[A-Za-z]{1,3}"))
            throw new ActionException("EXCEL.BAD_COLUMN", "'" + t + "' is not a column", "Give a column letter such as C or a number such as 3.");
        return CellReference.convertColStringToIndex(t.toUpperCase(Locale.ROOT));
    }

    private static int checkCol(int oneBased) {
        if (oneBased < 1 || oneBased > 16384) throw new ActionException("EXCEL.BAD_COLUMN", "Column number " + oneBased + " is out of range", "Columns are numbered 1 to 16384.");
        return oneBased - 1;
    }

    private static int rowIndex(int oneBased) {
        if (oneBased < 1 || oneBased > 1048576) throw new ActionException("EXCEL.BAD_ROW", "Row number " + oneBased + " is out of range", "Rows are numbered from 1.");
        return oneBased - 1;
    }

    private static int count(int n) {
        if (n < 1) throw new ActionException("EXCEL.BAD_COUNT", "Count must be at least 1", "Set count to 1 or more.");
        return n;
    }

    private static AreaReference area(WorkbookSession s, String range) {
        String r = range.toUpperCase(Locale.ROOT).trim();
        if (!r.contains(":")) r = r + ":" + r;
        try { return new AreaReference(r, s.wb.getSpreadsheetVersion()); }
        catch (RuntimeException e) { throw new ActionException("EXCEL.BAD_RANGE", "'" + range + "' is not a range", "Use an address such as A1:D20."); }
    }

    private static int lastCol(Sheet sh) {
        int max = -1;
        for (Row r : sh) max = Math.max(max, r.getLastCellNum() - 1);
        return max;
    }

    private static boolean blank(Cell c) {
        if (c == null) return true;
        CellType t = c.getCellType();
        return t == CellType.BLANK || (t == CellType.STRING && c.getStringCellValue().isBlank());
    }

    private static boolean blankRow(Row r) {
        if (r == null) return true;
        for (Cell c : r) if (!blank(c)) return false;
        return true;
    }

    /** Copies content and style of src to dst (same workbook); clears dst when src is null. */
    private static void copyCell(Cell src, Row dstRow, int dstCol) {
        if (src == null) { Cell d = dstRow.getCell(dstCol); if (d != null) dstRow.removeCell(d); return; }
        Cell dst = dstRow.getCell(dstCol);
        if (dst == null) dst = dstRow.createCell(dstCol);
        dst.setCellStyle(src.getCellStyle());
        switch (src.getCellType()) {
            case STRING -> dst.setCellValue(src.getStringCellValue());
            case NUMERIC -> dst.setCellValue(src.getNumericCellValue());
            case BOOLEAN -> dst.setCellValue(src.getBooleanCellValue());
            case FORMULA -> dst.setCellFormula(src.getCellFormula());
            case ERROR -> dst.setCellErrorValue(src.getErrorCellValue());
            default -> dst.setBlank();
        }
    }

    private static Row row(Sheet sh, int r) { Row x = sh.getRow(r); return x == null ? sh.createRow(r) : x; }

    /** Copies one sheet's values, formulas, column widths and (when both workbooks are the same type) styles. */
    private static void copySheetInto(Sheet src, Sheet dst) {
        Workbook dwb = dst.getWorkbook();
        boolean sameWb = src.getWorkbook() == dwb;
        boolean sameKind = src.getWorkbook().getClass() == dwb.getClass();
        Map<Integer, CellStyle> styles = new HashMap<>();
        int maxCol = -1;
        for (Row sr : src) {
            Row dr = dst.createRow(sr.getRowNum());
            if (sr.getZeroHeight()) dr.setZeroHeight(true);
            if (sr.isFormatted() || sr.getHeight() != src.getDefaultRowHeight()) dr.setHeight(sr.getHeight());
            for (Cell sc : sr) {
                maxCol = Math.max(maxCol, sc.getColumnIndex());
                Cell dc = dr.createCell(sc.getColumnIndex());
                if (sameWb) dc.setCellStyle(sc.getCellStyle());
                else if (sameKind) {
                    CellStyle st = styles.computeIfAbsent((int) sc.getCellStyle().getIndex(), k -> {
                        CellStyle n = dwb.createCellStyle();
                        n.cloneStyleFrom(sc.getCellStyle());
                        return n;
                    });
                    dc.setCellStyle(st);
                } else if (sc.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(sc)) {
                    CellStyle st = styles.computeIfAbsent(-1, k -> {
                        CellStyle n = dwb.createCellStyle();
                        n.setDataFormat(dwb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd hh:mm"));
                        return n;
                    });
                    dc.setCellStyle(st);
                }
                switch (sc.getCellType()) {
                    case STRING -> dc.setCellValue(sc.getStringCellValue());
                    case NUMERIC -> dc.setCellValue(sc.getNumericCellValue());
                    case BOOLEAN -> dc.setCellValue(sc.getBooleanCellValue());
                    case FORMULA -> {
                        try { dc.setCellFormula(sc.getCellFormula()); }
                        catch (RuntimeException e) { dc.setCellValue("=" + sc.getCellFormula()); }
                    }
                    case ERROR -> dc.setCellErrorValue(sc.getErrorCellValue());
                    default -> { }
                }
            }
        }
        for (int c = 0; c <= maxCol; c++) {
            dst.setColumnWidth(c, src.getColumnWidth(c));
            if (src.isColumnHidden(c)) dst.setColumnHidden(c, true);
        }
        for (int i = 0; i < src.getNumMergedRegions(); i++) dst.addMergedRegion(src.getMergedRegion(i).copy());
    }

    private static String uniqueSheetName(Workbook wb, String wanted) {
        String base = wanted.length() > 31 ? wanted.substring(0, 31) : wanted;
        if (wb.getSheetIndex(base) < 0) return base;
        for (int i = 2; ; i++) {
            String suffix = " (" + i + ")";
            String n = (base.length() + suffix.length() > 31 ? base.substring(0, 31 - suffix.length()) : base) + suffix;
            if (wb.getSheetIndex(n) < 0) return n;
        }
    }

    private static Workbook load(Path p) {
        if (!Files.exists(p)) throw new ActionException("EXCEL.NOT_FOUND", "Workbook not found: " + p, "Fix the path.");
        try (InputStream in = Files.newInputStream(p)) { return WorkbookFactory.create(in); }
        catch (IOException | RuntimeException e) {
            throw new ActionException("EXCEL.OPEN_FAILED", OfficeFile.cannotOpen("", p, e, OfficeFile.WORKBOOK), "Close the file in Excel and check it is a valid workbook.", true);
        }
    }

    private static Map<String, Object> out(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static BigDecimal n(long v) { return BigDecimal.valueOf(v); }

    // ------------------------------------------------------------------------------------------------
    // Workbook and sheet structure
    // ------------------------------------------------------------------------------------------------

    public Map<String, Object> appendWorkbook(ActionContext ctx, String path, String session) { return appendWorkbook(ctx, path, session, null); }

    @Action(id = "append_workbook", name = "Append workbook", category = "Workbook", capabilities = "filesystem",
            description = "Copy every sheet of another workbook file to the end of this workbook; clashing names get a number suffix.",
            panel = "path, [The file has a password: password] | session")
    @Output(name = "sheets", type = OoaType.LIST, description = "Names the copied sheets received.")
    public Map<String, Object> appendWorkbook(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Workbook file whose sheets are copied in.") String path,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "Password of that file, when it is encrypted.") Object password) {
        WorkbookSession s = session(ctx, session);
        List<Object> added = new ArrayList<>();
        try (Workbook other = load(ctx.resolvePath(path), OfficeCrypto.secret(password))) {
            for (int i = 0; i < other.getNumberOfSheets(); i++) {
                Sheet src = other.getSheetAt(i);
                Sheet dst = s.wb.createSheet(uniqueSheetName(s.wb, src.getSheetName()));
                copySheetInto(src, dst);
                added.add(dst.getSheetName());
            }
        } catch (IOException ignored) { }
        return out("sheets", added);
    }

    public Map<String, Object> appendWorksheet(ActionContext ctx, String path, String sourceSheet, String newName, String session) {
        return appendWorksheet(ctx, path, sourceSheet, newName, session, null, null);
    }

    @Action(id = "append_worksheet", name = "Append worksheet", category = "Sheets", capabilities = "filesystem",
            description = "Copy one sheet, chosen by name or position, from another workbook file to the end of this workbook.",
            panel = "path, [The file has a password: password], (Sheet to copy: By name = source_sheet / By position = source_index), new_name | session")
    @Output(name = "name", type = OoaType.STRING, description = "Name the copied sheet received.")
    public Map<String, Object> appendWorksheet(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Workbook file that holds the sheet.") String path,
            @Input(name = "source_sheet", type = OoaType.STRING, required = false, description = "Sheet to copy; the first sheet when empty.") String sourceSheet,
            @Input(name = "new_name", type = OoaType.STRING, required = false, description = "Name for the copy; the source name when empty.") String newName,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "Password of that file, when it is encrypted.") Object password,
            @Input(name = "source_index", type = OoaType.NUMBER, required = false, min = 1, description = "Position of the sheet to copy (1 = first); used when the sheet name is empty.") Integer sourceIndex) {
        WorkbookSession s = session(ctx, session);
        try (Workbook other = load(ctx.resolvePath(path), OfficeCrypto.secret(password))) {
            Sheet src;
            if (sourceSheet != null && !sourceSheet.isBlank()) src = other.getSheet(sourceSheet);
            else if (sourceIndex != null) {
                if (sourceIndex > other.getNumberOfSheets())
                    throw new ActionException("EXCEL.NO_SHEET", "Sheet " + sourceIndex + " not found in " + path + ", which has " + other.getNumberOfSheets() + " sheets", "Use a position from 1 to " + other.getNumberOfSheets() + ".");
                src = other.getSheetAt(sourceIndex - 1);
            } else src = other.getSheetAt(0);
            if (src == null) throw new ActionException("EXCEL.NO_SHEET", "Sheet '" + sourceSheet + "' not found in " + path, "Check the sheet name in the source workbook.");
            Sheet dst = s.wb.createSheet(uniqueSheetName(s.wb, newName == null || newName.isBlank() ? src.getSheetName() : newName));
            copySheetInto(src, dst);
            return out("name", dst.getSheetName());
        } catch (IOException e) { throw new ActionException("EXCEL.OPEN_FAILED", e.getMessage(), "Check that the workbook exists, is a valid .xlsx or .xls file, and is not open in Excel with a lock."); }
    }

    @Action(id = "copy_sheet", name = "Copy worksheet", category = "Sheets", description = "Duplicate a worksheet inside the same workbook under a new name.",
            panel = "sheet, new_name | session")
    @Output(name = "name", type = OoaType.STRING, description = "Name of the new sheet.")
    public Map<String, Object> copySheet(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet to copy; active sheet when empty.") String sheet,
            @Input(name = "new_name", type = OoaType.STRING, required = false, description = "Name for the copy; a numbered name when empty.") String newName,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet src = sheet(s, sheet);
        if (newName != null && !newName.isBlank() && s.wb.getSheetIndex(newName) >= 0)
            throw new ActionException("EXCEL.SHEET_EXISTS", "Sheet '" + newName + "' already exists", "Choose another name.");
        Sheet copy = s.wb.cloneSheet(s.wb.getSheetIndex(src));
        int idx = s.wb.getSheetIndex(copy);
        if (newName != null && !newName.isBlank()) {
            try { s.wb.setSheetName(idx, sheetName(newName)); }
            catch (IllegalArgumentException e) { s.wb.removeSheetAt(idx); throw new ActionException("EXCEL.BAD_SHEET_NAME", e.getMessage(), "Sheet names are at most 31 characters and cannot contain : \\ / ? * [ ]."); }
        }
        return out("name", s.wb.getSheetName(idx));
    }

    /**
     * Excel's rules for a sheet name, checked before POI sees it: POI cut names longer than 31 characters silently, so later
     * steps using the full name did not find the sheet.
     */
    static String sheetName(String name) {
        if (name == null || name.isBlank()) throw new ActionException("EXCEL.BAD_SHEET", "A sheet name cannot be empty", "Give the sheet a name.");
        if (name.length() > 31) throw new ActionException("EXCEL.BAD_SHEET", "Sheet name '" + name + "' has " + name.length() + " characters; Excel allows at most 31", "Shorten the sheet name to 31 characters or fewer.");
        if (name.matches(".*[:\\\\/?*\\[\\]].*")) throw new ActionException("EXCEL.BAD_SHEET", "Sheet name '" + name + "' contains one of : \\ / ? * [ ]", "Remove : \\ / ? * [ ] from the sheet name.");
        if (name.startsWith("'") || name.endsWith("'")) throw new ActionException("EXCEL.BAD_SHEET", "Sheet name '" + name + "' cannot start or end with an apostrophe", "Remove the apostrophe at the start or end of the sheet name.");
        if (name.equalsIgnoreCase("History")) throw new ActionException("EXCEL.BAD_SHEET", "'History' is reserved by Excel", "Choose another sheet name; Excel keeps History for itself.");
        return name;
    }

    public Map<String, Object> renameSheet(ActionContext ctx, String sheet, String newName, String session) { return renameSheet(ctx, sheet, newName, session, null); }

    @Action(id = "rename_sheet", name = "Rename worksheet", category = "Sheets", description = "Give a worksheet, chosen by name or position, a new name.",
            panel = "(Sheet by: Name = sheet / Position = index), new_name | session")
    public Map<String, Object> renameSheet(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, visibleWhen = "index=", description = "Current sheet name.") String sheet,
            @Input(name = "new_name", type = OoaType.STRING, description = "New sheet name.") String newName,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "index", type = OoaType.NUMBER, required = false, visibleWhen = "sheet=", min = 1, description = D_INDEX) Integer index) {
        WorkbookSession s = session(ctx, session);
        int idx = s.wb.getSheetIndex(sheetByNameOrIndex(s, sheet, index));
        int clash = s.wb.getSheetIndex(newName);
        if (clash >= 0 && clash != idx) throw new ActionException("EXCEL.SHEET_EXISTS", "Sheet '" + newName + "' already exists", "Choose another name.");
        try { s.wb.setSheetName(idx, sheetName(newName)); }
        catch (IllegalArgumentException e) { throw new ActionException("EXCEL.BAD_SHEET_NAME", e.getMessage(), "Sheet names are at most 31 characters and cannot contain : \\ / ? * [ ]."); }
        return Map.of();
    }

    public Map<String, Object> sheetCount(ActionContext ctx, String session) { return sheetCount(ctx, session, true); }

    @Action(id = "sheet_count", name = "Get sheet count", category = "Sheets", idempotent = true, description = "Count the worksheets in the workbook, with or without the hidden ones.",
            panel = "include_hidden | session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of worksheets.")
    public Map<String, Object> sheetCount(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "include_hidden", type = OoaType.BOOLEAN, required = false, defaultValue = "true", newStepDefault = "false", description = "Count hidden sheets too.") boolean includeHidden) {
        return out("count", n(((List<?>) getSheetNames(ctx, session, includeHidden).get("names")).size()));
    }

    @Action(id = "get_current_sheet_name", name = "Get current sheet name", category = "Sheets", idempotent = true, description = "Return the name of the active worksheet.",
            panel = "session")
    @Output(name = "name", type = OoaType.STRING, description = "Active sheet name.")
    public Map<String, Object> currentSheet(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        return out("name", s.wb.getSheetName(s.wb.getActiveSheetIndex()));
    }

    private static void activate(WorkbookSession s, int idx) {
        if (s.wb.isSheetHidden(idx) || s.wb.isSheetVeryHidden(idx)) s.wb.setSheetHidden(idx, false);
        for (int i = 0; i < s.wb.getNumberOfSheets(); i++) s.wb.getSheetAt(i).setSelected(i == idx);
        s.wb.setActiveSheet(idx);
    }

    public Map<String, Object> switchSheet(ActionContext ctx, String sheet, String session) { return switchSheet(ctx, sheet, session, null); }

    @Action(id = "switch_sheet", name = "Switch to sheet", category = "Sheets",
            description = "Make a worksheet, chosen by name or position, the active one; later steps with an empty sheet input work on it.",
            panel = "(Sheet by: Name = sheet / Position = index) | session")
    public Map<String, Object> switchSheet(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, visibleWhen = "index=", description = "Sheet name to activate.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "index", type = OoaType.NUMBER, required = false, visibleWhen = "sheet=", min = 1, description = D_INDEX) Integer index) {
        WorkbookSession s = session(ctx, session);
        activate(s, s.wb.getSheetIndex(sheetByNameOrIndex(s, sheet, index)));
        return Map.of();
    }

    public Map<String, Object> hideSheet(ActionContext ctx, String sheet, String session) { return hideSheet(ctx, sheet, session, null); }

    @Action(id = "hide_sheet", name = "Hide sheet", category = "Sheets", description = "Hide a worksheet chosen by name or position; at least one sheet must stay visible.",
            panel = "(Sheet by: Name = sheet / Position = index) | session")
    public Map<String, Object> hideSheet(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, visibleWhen = "index=", description = "Sheet to hide.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "index", type = OoaType.NUMBER, required = false, visibleWhen = "sheet=", min = 1, description = D_INDEX) Integer index) {
        WorkbookSession s = session(ctx, session);
        int idx = s.wb.getSheetIndex(sheetByNameOrIndex(s, sheet, index));
        int otherVisible = -1;
        for (int i = 0; i < s.wb.getNumberOfSheets(); i++) if (i != idx && !s.wb.isSheetHidden(i) && !s.wb.isSheetVeryHidden(i)) { otherVisible = i; break; }
        if (otherVisible < 0) throw new ActionException("EXCEL.LAST_VISIBLE_SHEET", "Cannot hide the only visible sheet", "Unhide or create another sheet first.");
        if (s.wb.getActiveSheetIndex() == idx) activate(s, otherVisible);
        s.wb.getSheetAt(idx).setSelected(false);
        s.wb.setSheetHidden(idx, true);
        return Map.of();
    }

    public Map<String, Object> unhideSheet(ActionContext ctx, String sheet, String session) { return unhideSheet(ctx, sheet, session, null); }

    @Action(id = "unhide_sheet", name = "Unhide sheet", category = "Sheets", description = "Make a hidden worksheet, chosen by name or position, visible again.",
            panel = "(Sheet by: Name = sheet / Position = index) | session")
    public Map<String, Object> unhideSheet(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, visibleWhen = "index=", description = "Sheet to show.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "index", type = OoaType.NUMBER, required = false, visibleWhen = "sheet=", min = 1, description = D_INDEX) Integer index) {
        WorkbookSession s = session(ctx, session);
        s.wb.setSheetHidden(s.wb.getSheetIndex(sheetByNameOrIndex(s, sheet, index)), false);
        return Map.of();
    }

    @Action(id = "unhide_all_sheets", name = "Unhide all sheets", category = "Sheets", description = "Make every hidden worksheet visible.",
            panel = "session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of sheets that were hidden.")
    public Map<String, Object> unhideAllSheets(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        int n = 0;
        for (int i = 0; i < s.wb.getNumberOfSheets(); i++)
            if (s.wb.isSheetHidden(i) || s.wb.isSheetVeryHidden(i)) { s.wb.setSheetHidden(i, false); n++; }
        return out("count", n(n));
    }

    // ------------------------------------------------------------------------------------------------
    // Rows, columns and cells
    // ------------------------------------------------------------------------------------------------

    @Action(id = "insert_rows", name = "Insert rows", category = "Rows and columns", description = "Insert empty rows before a row number, moving the rows below down.",
            panel = "row, count | sheet, session")
    public Map<String, Object> insertRows(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, example = "3", min = 1, description = "1-based row number the new rows go before.") int row,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many rows to insert.") int count,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        int start = rowIndex(row), k = count(count);
        if (start <= sh.getLastRowNum() && sh.getPhysicalNumberOfRows() > 0) sh.shiftRows(start, sh.getLastRowNum(), k, true, false);
        return Map.of();
    }

    @Action(id = "delete_rows", name = "Delete rows", category = "Rows and columns", description = "Delete whole rows and move the rows below up.",
            panel = "row, count | sheet, session")
    public Map<String, Object> deleteRows(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, example = "3", min = 1, description = "1-based number of the first row to delete.") int row,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many rows to delete.") int count,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        removeRows(sh, rowIndex(row), count(count));
        return Map.of();
    }

    private static void removeRows(Sheet sh, int start, int k) {
        int last = sh.getLastRowNum();
        for (int r = start; r < start + k && r <= last; r++) { Row x = sh.getRow(r); if (x != null) sh.removeRow(x); }
        if (start + k <= last) sh.shiftRows(start + k, last, -k, true, false);
    }

    @Action(id = "insert_columns", name = "Insert columns", category = "Rows and columns", description = "Insert empty columns before a column, moving the columns to the right.",
            panel = "column, count | sheet, session")
    public Map<String, Object> insertColumns(ActionContext ctx,
            @Input(name = "column", example = "C", description = "Column letter or 1-based number the new columns go before.") Object column,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many columns to insert.") int count,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        int start = columnIndex(column), k = count(count), last = lastCol(sh);
        if (start <= last) sh.shiftColumns(start, last, k);
        return Map.of();
    }

    @Action(id = "delete_columns", name = "Delete columns", category = "Rows and columns", description = "Delete whole columns and move the columns to the right leftwards.",
            panel = "column, count | sheet, session")
    public Map<String, Object> deleteColumns(ActionContext ctx,
            @Input(name = "column", example = "C", description = "Column letter or 1-based number of the first column to delete.") Object column,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many columns to delete.") int count,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        int start = columnIndex(column), k = count(count), last = lastCol(sh);
        for (Row r : sh) for (int c = start; c < start + k; c++) { Cell x = r.getCell(c); if (x != null) r.removeCell(x); }
        if (start + k <= last) sh.shiftColumns(start + k, last, -k);
        return Map.of();
    }

    @Action(id = "delete_cells", name = "Delete cells", category = "Cells",
            description = "Delete the cells of a range, or of the current selection, and close the gap by moving the cells below up or the cells to the right left.",
            panel = "(Cells: The selection or active cell = / A specific range = range), shift | sheet, session")
    public Map<String, Object> deleteCells(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, example = "B2:C3",
                    description = "Cell or range to delete; when empty, the range chosen by select_range or the cell chosen by go_to_cell (the sheet's active cell).") String range,
            @Input(name = "shift", type = OoaType.STRING, required = false, defaultValue = "\"up\"", newStepDefault = "\"left\"", enumValues = {"up", "left", "entire_row", "entire_column"},
                    description = "up or left moves the remaining cells into the gap; entire_row or entire_column deletes the whole rows or columns the range touches.") String shift,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        AreaReference a = area(s, range == null || range.isBlank() ? selectionOf(s, sh) : range);
        int r0 = a.getFirstCell().getRow(), r1 = a.getLastCell().getRow(), c0 = a.getFirstCell().getCol(), c1 = a.getLastCell().getCol();
        if ("entire_row".equalsIgnoreCase(shift)) removeRows(sh, r0, r1 - r0 + 1);
        else if ("entire_column".equalsIgnoreCase(shift)) {
            int k = c1 - c0 + 1, last = lastCol(sh);
            for (Row r : sh) for (int c = c0; c <= c1; c++) { Cell x = r.getCell(c); if (x != null) r.removeCell(x); }
            if (c1 + 1 <= last) sh.shiftColumns(c1 + 1, last, -k);
        } else if ("left".equalsIgnoreCase(shift)) {
            int w = c1 - c0 + 1;
            for (int r = r0; r <= r1; r++) {
                Row row = sh.getRow(r);
                if (row == null) continue;
                int last = row.getLastCellNum() - 1;
                for (int c = c0; c <= last; c++) copyCell(c + w <= last ? row.getCell(c + w) : null, row, c);
            }
        } else if ("up".equalsIgnoreCase(shift) || shift == null) {
            int h = r1 - r0 + 1, last = sh.getLastRowNum();
            for (int r = r0; r <= last; r++) {
                Row src = r + h <= last ? sh.getRow(r + h) : null;
                Row dst = sh.getRow(r);
                for (int c = c0; c <= c1; c++) {
                    Cell from = src == null ? null : src.getCell(c);
                    if (from == null && dst == null) continue;
                    copyCell(from, dst == null ? (dst = sh.createRow(r)) : dst, c);
                }
            }
        } else throw new ActionException("EXCEL.BAD_SHIFT", "Shift must be up or left, not '" + shift + "'", "Use up or left.");
        return Map.of();
    }

    /** The session's selection when it was made on this sheet (its top-left is the sheet's active cell), else the sheet's active cell. */
    private static String selectionOf(WorkbookSession s, Sheet sh) {
        CellAddress a = sh.getActiveCell();
        if (s.selection != null && a != null && s.wb.getSheetIndex(sh) == s.wb.getActiveSheetIndex()
                && a.formatAsString().equalsIgnoreCase(s.selection.split(":")[0])) return s.selection;
        if (a == null) throw new ActionException("EXCEL.NO_SELECTION", "No range given and the sheet has no active cell",
                "Set the range, or run select_range or go_to_cell first.");
        return a.formatAsString();
    }

    @Action(id = "hide_rows", name = "Hide rows", category = "Rows and columns", description = "Hide one or more rows.",
            panel = "row, count | sheet, session")
    public Map<String, Object> hideRows(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, min = 1, description = "1-based number of the first row.") int row,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many rows.") int count,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        for (int r = rowIndex(row), e = r + count(count); r < e; r++) row(sh, r).setZeroHeight(true);
        return Map.of();
    }

    @Action(id = "unhide_rows", name = "Unhide rows", category = "Rows and columns", description = "Show hidden rows again.",
            panel = "row, count | sheet, session")
    public Map<String, Object> unhideRows(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, min = 1, description = "1-based number of the first row.") int row,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many rows.") int count,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        for (int r = rowIndex(row), e = r + count(count); r < e; r++) { Row x = sh.getRow(r); if (x != null) x.setZeroHeight(false); }
        return Map.of();
    }

    @Action(id = "hide_columns", name = "Hide columns", category = "Rows and columns", description = "Hide one or more columns.",
            panel = "column, count | sheet, session")
    public Map<String, Object> hideColumns(ActionContext ctx,
            @Input(name = "column", example = "B", description = "Column letter or 1-based number of the first column.") Object column,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many columns.") int count,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        for (int c = columnIndex(column), e = c + count(count); c < e; c++) sh.setColumnHidden(c, true);
        return Map.of();
    }

    @Action(id = "unhide_columns", name = "Unhide columns", category = "Rows and columns", description = "Show hidden columns again.",
            panel = "column, count | sheet, session")
    public Map<String, Object> unhideColumns(ActionContext ctx,
            @Input(name = "column", example = "B", description = "Column letter or 1-based number of the first column.") Object column,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many columns.") int count,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        for (int c = columnIndex(column), e = c + count(count); c < e; c++) sh.setColumnHidden(c, false);
        return Map.of();
    }

    public Map<String, Object> removeBlankRows(ActionContext ctx, String sheet, String session) { return removeBlankRows(ctx, sheet, session, null, null); }

    @Action(id = "remove_blank_rows", name = "Remove blank rows", category = "Rows and columns",
            description = "Delete every empty row inside the used area, or between two rows, and close the gaps.",
            panel = "(From: The first row = / A specific row = start_row), (To: The last row with data = / A specific row = end_row) | sheet, session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of rows removed.")
    public Map<String, Object> removeBlankRows(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "start_row", type = OoaType.NUMBER, required = false, min = 1, description = "First row to check (1 = first row); the first row when empty.") Integer startRow,
            @Input(name = "end_row", type = OoaType.NUMBER, required = false, min = 1, description = "Last row to check; the last row with data when empty.") Integer endRow) {
        Sheet sh = sheet(session(ctx, session), sheet);
        if (startRow != null && endRow != null && endRow < startRow)
            throw new ActionException("EXCEL.BAD_RANGE", "End row " + endRow + " is before start row " + startRow, "Give an end row at or after the start row.");
        int removed = 0;
        int last = sh.getLastRowNum();
        if (endRow == null)  // trailing blanks of the whole sheet are not counted
            while (last >= 0 && blankRow(sh.getRow(last))) { Row x = sh.getRow(last); if (x != null) sh.removeRow(x); last--; }
        else last = Math.min(last, endRow - 1);
        int first = startRow == null ? 0 : startRow - 1;
        // inside a given range every blank row counts; for the whole sheet the last row always holds data
        for (int r = endRow == null ? last - 1 : last; r >= first; r--) {
            if (!blankRow(sh.getRow(r))) continue;
            removeRows(sh, r, 1);
            removed++;
        }
        return out("count", n(removed));
    }

    // ------------------------------------------------------------------------------------------------
    // Ranges: copy, clear, fill, remove duplicates, column widths and row heights (gap G01, 3 Nov 2026)
    // ------------------------------------------------------------------------------------------------

    @Action(id = "copy_range", name = "Copy range", category = "Cells",
            description = "Copy a range to another place on the same sheet or another sheet of the workbook, like copy and paste in Excel: everything, values only, formulas only or formats only. Relative cell references in formulas move with the copy.",
            panel = "range, destination, paste | sheet, destination_sheet, session")
    @Output(name = "range", type = OoaType.STRING, description = "Address of the cells written, e.g. E2:G10.")
    public Map<String, Object> copyRange(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, pattern = RANGE, example = "A1:C10", description = "Cells to copy.") String range,
            @Input(name = "destination", type = OoaType.STRING, pattern = CELL, example = "E1", description = "Top-left cell to paste to.") String destination,
            @Input(name = "paste", type = OoaType.STRING, required = false, defaultValue = "\"all\"", enumValues = {"all", "values", "formulas", "formats"},
                    description = "all copies contents and formats; values pastes the calculated values (no formulas, destination formats kept); formulas copies contents without formats; formats copies only the formats.") String paste,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet to copy from; active sheet when empty.") String sheet,
            @Input(name = "destination_sheet", type = OoaType.STRING, required = false, description = "Sheet to paste to; the sheet copied from when empty.") String destinationSheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet from = sheet(s, sheet);
        Sheet to = destinationSheet == null || destinationSheet.isBlank() ? from : sheet(s, destinationSheet);
        String mode = paste == null || paste.isBlank() ? "all" : paste.toLowerCase(Locale.ROOT);
        if (!Set.of("all", "values", "formulas", "formats").contains(mode))
            throw new ActionException("EXCEL.BAD_PASTE", "Paste must be all, values, formulas or formats, not '" + paste + "'", "Pick one of the four.");
        AreaReference a = area(s, range);
        CellReference d = new CellReference(destination.toUpperCase(Locale.ROOT));
        int r0 = a.getFirstCell().getRow(), r1 = a.getLastCell().getRow(), c0 = a.getFirstCell().getCol(), c1 = a.getLastCell().getCol();
        int dr = d.getRow() - r0, dc = d.getCol() - c0;
        SpreadsheetVersion v = s.wb.getSpreadsheetVersion();
        if (d.getRow() + (r1 - r0) > v.getLastRowIndex() || d.getCol() + (c1 - c0) > v.getLastColumnIndex())
            throw new ActionException("EXCEL.BAD_RANGE", "The copy would go past the edge of the sheet", "Pick a destination nearer the top-left.");
        FormulaEvaluator ev = evaluator(s);
        // read everything first, so a destination that overlaps the source is still copied correctly
        Snap[][] cells = new Snap[r1 - r0 + 1][c1 - c0 + 1];
        Object[][] values = new Object[r1 - r0 + 1][c1 - c0 + 1];
        for (int r = r0; r <= r1; r++) {
            Row row = from.getRow(r);
            for (int c = c0; c <= c1; c++) {
                Cell x = row == null ? null : row.getCell(c);
                cells[r - r0][c - c0] = snap(x);
                if (mode.equals("values") && x != null) values[r - r0][c - c0] = read(x, ev);
            }
        }
        for (int r = r0; r <= r1; r++) {
            Row dst = row(to, r + dr);
            for (int c = c0; c <= c1; c++) {
                Snap x = cells[r - r0][c - c0];
                int col = c + dc;
                switch (mode) {
                    case "all" -> restore(shifted(s, from, x, dr, dc), dst, col);
                    case "formulas" -> {
                        CellStyle keep = dst.getCell(col) == null ? null : dst.getCell(col).getCellStyle();
                        restore(shifted(s, from, x, dr, dc), dst, col);
                        Cell t = dst.getCell(col);
                        if (t != null && keep != null) t.setCellStyle(keep);
                        else if (t != null) t.setCellStyle(s.wb.getCellStyleAt(0));
                    }
                    case "values" -> {
                        Object val = values[r - r0][c - c0];
                        Cell t = dst.getCell(col);
                        if (val == null) { if (t != null) t.setBlank(); continue; }
                        if (t == null) t = dst.createCell(col);
                        if (val instanceof BigDecimal b) t.setCellValue(b.doubleValue());
                        else if (val instanceof Number nn) t.setCellValue(nn.doubleValue());
                        else if (val instanceof Boolean b) t.setCellValue(b);
                        else if (val instanceof LocalDateTime ldt) t.setCellValue(ldt);
                        else t.setCellValue(Values.text(val));
                        if (x != null && x.type() == CellType.NUMERIC && DateUtil.isADateFormat(x.style().getDataFormat(), x.style().getDataFormatString())
                                && !DateUtil.isADateFormat(t.getCellStyle().getDataFormat(), t.getCellStyle().getDataFormatString()))
                            t.setCellStyle(x.style());  // a date pasted as a value stays a date
                    }
                    default -> {  // formats
                        if (x == null) continue;
                        Cell t = dst.getCell(col);
                        (t == null ? dst.createCell(col) : t).setCellStyle(x.style());
                    }
                }
            }
        }
        return out("range", addr(r0 + dr, c0 + dc) + ":" + addr(r1 + dr, c1 + dc));
    }

    /** The snapshot with a formula's relative references moved by dr rows and dc columns, as Excel does when pasting. */
    private static Snap shifted(WorkbookSession s, Sheet sh, Snap x, int dr, int dc) {
        if (x == null || x.type() != CellType.FORMULA || (dr == 0 && dc == 0)) return x;
        return new Snap(CellType.FORMULA, shiftFormula(s, sh, (String) x.value(), dr, dc), x.style());
    }

    private static String shiftFormula(WorkbookSession s, Sheet sh, String formula, int dr, int dc) {
        FormulaParsingWorkbook fpw = s.wb instanceof XSSFWorkbook x ? XSSFEvaluationWorkbook.create(x)
                : org.apache.poi.hssf.usermodel.HSSFEvaluationWorkbook.create((org.apache.poi.hssf.usermodel.HSSFWorkbook) s.wb);
        Ptg[] ptgs = FormulaParser.parse(formula, fpw, FormulaType.CELL, s.wb.getSheetIndex(sh));
        SpreadsheetVersion v = s.wb.getSpreadsheetVersion();
        for (Ptg p : ptgs) {
            if (p instanceof RefPtgBase r) {
                if (r.isRowRelative()) r.setRow(checkRow(r.getRow() + dr, v));
                if (r.isColRelative()) r.setColumn(checkColumn(r.getColumn() + dc, v));
            } else if (p instanceof AreaPtgBase a) {
                if (a.isFirstRowRelative()) a.setFirstRow(checkRow(a.getFirstRow() + dr, v));
                if (a.isLastRowRelative()) a.setLastRow(checkRow(a.getLastRow() + dr, v));
                if (a.isFirstColRelative()) a.setFirstColumn(checkColumn(a.getFirstColumn() + dc, v));
                if (a.isLastColRelative()) a.setLastColumn(checkColumn(a.getLastColumn() + dc, v));
            }
        }
        return FormulaRenderer.toFormulaString((FormulaRenderingWorkbook) fpw, ptgs);
    }

    /**
     * A formula with its references to cells of rows r0..r1, columns c0..c1 of this sheet moved to where those rows went
     * (moved: old row to new row). A reference to a removed row is left as it was; an area keeps its first and last
     * rows mapped to the nearest rows that stay.
     */
    private static String followMoves(WorkbookSession s, Sheet sh, String formula, Map<Integer, Integer> moved, int r0, int r1, int c0, int c1) {
        FormulaParsingWorkbook fpw = s.wb instanceof XSSFWorkbook x ? XSSFEvaluationWorkbook.create(x)
                : org.apache.poi.hssf.usermodel.HSSFEvaluationWorkbook.create((org.apache.poi.hssf.usermodel.HSSFWorkbook) s.wb);
        Ptg[] ptgs;
        try { ptgs = FormulaParser.parse(formula, fpw, FormulaType.CELL, s.wb.getSheetIndex(sh)); }
        catch (RuntimeException e) { return formula; }
        boolean changed = false;
        for (Ptg p : ptgs) {
            if (p.getClass() == RefPtg.class || p instanceof Ref3DPxg rx && sh.getSheetName().equalsIgnoreCase(rx.getSheetName())) {
                RefPtgBase r = (RefPtgBase) p;
                if (r.getColumn() >= c0 && r.getColumn() <= c1 && moved.containsKey(r.getRow()) && moved.get(r.getRow()) != r.getRow()) {
                    r.setRow(moved.get(r.getRow())); changed = true;
                }
            } else if (p.getClass() == AreaPtg.class || p instanceof Area3DPxg ax && sh.getSheetName().equalsIgnoreCase(ax.getSheetName())) {
                AreaPtgBase a = (AreaPtgBase) p;
                if (a.getLastColumn() < c0 || a.getFirstColumn() > c1 || a.getLastRow() < r0 || a.getFirstRow() > r1) continue;
                int first = a.getFirstRow(), last = a.getLastRow();
                if (first >= r0 && first <= r1) {  // the nearest row at or after it that stays
                    int k = first;
                    while (k <= r1 && !moved.containsKey(k)) k++;
                    first = k <= r1 ? moved.get(k) : r0 + moved.size();
                }
                if (last >= r0 && last <= r1) {    // the nearest row at or before it that stays
                    int k = last;
                    while (k >= r0 && !moved.containsKey(k)) k--;
                    last = k >= r0 ? moved.get(k) : r0 - 1;
                }
                if (last < first) continue;   // every row of the area went: leave it as it was
                if (first != a.getFirstRow() || last != a.getLastRow()) { a.setFirstRow(first); a.setLastRow(last); changed = true; }
            }
        }
        return changed ? FormulaRenderer.toFormulaString((FormulaRenderingWorkbook) fpw, ptgs) : formula;
    }

    private static int checkRow(int r, SpreadsheetVersion v) {
        if (r < 0 || r > v.getLastRowIndex()) throw new ActionException("EXCEL.BAD_RANGE", "A formula would refer to a row outside the sheet after the copy",
                "Copy to a place where the formula's references stay on the sheet, or paste values.");
        return r;
    }

    private static int checkColumn(int c, SpreadsheetVersion v) {
        if (c < 0 || c > v.getLastColumnIndex()) throw new ActionException("EXCEL.BAD_RANGE", "A formula would refer to a column outside the sheet after the copy",
                "Copy to a place where the formula's references stay on the sheet, or paste values.");
        return c;
    }

    @Action(id = "clear_range", name = "Clear range", category = "Cells",
            description = "Clear the contents, the formats or both of a range, or of the current selection; the cells stay where they are (Delete cells moves the cells around them).",
            panel = "(Cells: The selection or active cell = / A specific range = range), clear | sheet, session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of cells that held contents or formats and were cleared.")
    public Map<String, Object> clearRange(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, example = "B2:D20",
                    description = "Cell or range to clear; when empty, the range chosen by select_range or the cell chosen by go_to_cell.") String range,
            @Input(name = "clear", type = OoaType.STRING, required = false, defaultValue = "\"contents\"", enumValues = {"contents", "formats", "all"},
                    description = "contents empties the cells and keeps their formats (as the Delete key does); formats resets the formats and keeps the contents; all does both.") String clear,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        String mode = clear == null || clear.isBlank() ? "contents" : clear.toLowerCase(Locale.ROOT);
        if (!Set.of("contents", "formats", "all").contains(mode))
            throw new ActionException("EXCEL.BAD_CLEAR", "Clear must be contents, formats or all, not '" + clear + "'", "Pick one of the three.");
        AreaReference a = area(s, range == null || range.isBlank() ? selectionOf(s, sh) : range);
        CellStyle plain = s.wb.getCellStyleAt(0);
        int count = 0;
        for (int r = a.getFirstCell().getRow(); r <= a.getLastCell().getRow(); r++) {
            Row row = sh.getRow(r);
            if (row == null) continue;
            for (int c = a.getFirstCell().getCol(); c <= a.getLastCell().getCol(); c++) {
                Cell x = row.getCell(c);
                if (x == null) continue;
                boolean had = x.getCellType() != CellType.BLANK || x.getCellStyle().getIndex() != 0;
                switch (mode) {
                    case "contents" -> { if (x.getCellType() != CellType.BLANK) x.setBlank(); }
                    case "formats" -> x.setCellStyle(plain);
                    default -> row.removeCell(x);
                }
                if (had) count++;
            }
        }
        return out("count", n(count));
    }

    @Action(id = "fill_range", name = "Fill down or right", category = "Cells",
            description = "Copy the first row of a range down to its other rows, or its first column right to its other columns, like Excel's Fill Down and Fill Right: values, formulas (with relative references moved) and formats.",
            panel = "range, direction | sheet, session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of cells filled, not counting the first row (or column) that is copied: E2:E6 down fills 4 cells.")
    @Output(name = "range_cells", type = OoaType.NUMBER, description = "Number of cells in the whole range, the copied row or column included (5 for E2:E6).")
    public Map<String, Object> fillRange(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, pattern = RANGE, example = "D2:D50", description = "Range to fill, including the first row (or column) that is copied.") String range,
            @Input(name = "direction", type = OoaType.STRING, required = false, defaultValue = "\"down\"", enumValues = {"down", "right"},
                    description = "down copies the top row to the rows below it; right copies the left column to the columns right of it.") String direction,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        boolean right = "right".equalsIgnoreCase(direction);
        if (!right && direction != null && !direction.isBlank() && !"down".equalsIgnoreCase(direction))
            throw new ActionException("EXCEL.BAD_DIRECTION", "Direction must be down or right, not '" + direction + "'", "Use down or right.");
        AreaReference a = area(s, range);
        int r0 = a.getFirstCell().getRow(), r1 = a.getLastCell().getRow(), c0 = a.getFirstCell().getCol(), c1 = a.getLastCell().getCol();
        int count = 0;
        if (right) {
            for (int r = r0; r <= r1; r++) {
                Row row = sh.getRow(r);
                Snap x = row == null ? null : snap(row.getCell(c0));
                if (row == null && x == null) continue;
                for (int c = c0 + 1; c <= c1; c++) { restore(shifted(s, sh, x, 0, c - c0), row(sh, r), c); count++; }
            }
        } else {
            Row top = sh.getRow(r0);
            for (int c = c0; c <= c1; c++) {
                Snap x = top == null ? null : snap(top.getCell(c));
                for (int r = r0 + 1; r <= r1; r++) { restore(shifted(s, sh, x, r - r0, 0), row(sh, r), c); count++; }
            }
        }
        // RU-050: the count is the cells written; range_cells is the size people often expect to see
        return out("count", n(count), "range_cells", n((r1 - r0 + 1) * (c1 - c0 + 1)));
    }

    @Action(id = "remove_duplicates", name = "Remove duplicate rows", category = "Cells",
            description = "Remove the rows of a range (or of the used area) that repeat an earlier row, comparing all columns or only the chosen ones, like Excel's Remove Duplicates; the first of each set is kept and the rows below move up inside the range.",
            panel = "sheet, range, header, columns | match_case, session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of rows removed.")
    @Output(name = "remaining", type = OoaType.NUMBER, description = "Number of rows left in the range, the header row not counted.")
    public Map<String, Object> removeDuplicates(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, example = "A1:F200", description = "Range to check; the used area when empty.") String range,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, description = "The first row is a header and is kept as it is; the workbook's open setting (true by default) when empty.") Boolean header,
            @Input(name = "columns", type = OoaType.LIST, required = false, example = "[\"Invoice\", \"Vendor\"]",
                    description = "Columns that make a row a duplicate: header names, letters or 1-based sheet column numbers; all columns of the range when empty.") List<Object> columns,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Treat \"ACME\" and \"acme\" as different; Excel treats them as the same.") boolean matchCase,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        boolean hdr = header == null ? s.header : header;
        String rg = range;
        if (rg == null || rg.isBlank()) {
            rg = (String) getTableRange(ctx, sh.getSheetName(), session).get("range");
            if (rg.isEmpty()) return out("count", n(0), "remaining", n(0));
        }
        AreaReference a = area(s, rg);
        FormulaEvaluator ev = evaluator(s);
        int r0 = a.getFirstCell().getRow() + (hdr ? 1 : 0), r1 = a.getLastCell().getRow();
        int c0 = a.getFirstCell().getCol(), c1 = a.getLastCell().getCol();
        Row headRow = hdr ? sh.getRow(a.getFirstCell().getRow()) : null;
        List<Integer> keys = new ArrayList<>();
        if (columns == null || columns.isEmpty()) for (int c = c0; c <= c1; c++) keys.add(c);
        else for (Object col : columns) {
            int k = resolveColumn(col, headRow, ev);
            if (k < c0 || k > c1) throw new ActionException("EXCEL.BAD_COLUMN", "Column '" + Values.text(col) + "' is outside the range " + rg, "Pick columns inside the range.");
            keys.add(k);
        }
        Set<List<Object>> seen = new HashSet<>();
        List<Snap[]> kept = new ArrayList<>();
        Map<Integer, Integer> moved = new HashMap<>();  // old row -> new row, for the rows that stay
        int total = 0;
        for (int r = r0; r <= r1; r++) {
            Row row = sh.getRow(r);
            total++;
            List<Object> key = new ArrayList<>();
            for (int k : keys) {
                Object v = row == null ? null : read(row.getCell(k), ev);
                if (v instanceof BigDecimal b) v = b.stripTrailingZeros();
                else if (v instanceof String t) { t = t.trim(); v = matchCase ? t : t.toLowerCase(Locale.ROOT); if (((String) v).isEmpty()) v = null; }
                key.add(v);
            }
            if (!seen.add(key)) continue;
            Snap[] cells = new Snap[c1 - c0 + 1];
            for (int c = c0; c <= c1; c++) cells[c - c0] = row == null ? null : snap(row.getCell(c));
            moved.put(r, r0 + kept.size());
            kept.add(cells);
        }
        if (kept.size() == total) return out("count", n(0), "remaining", n(total));
        // formulas follow the cells they point at, as when Excel moves cells: =C5*0.2 moved up a row becomes =C4*0.2,
        // and a total such as =SUM(C2:C5) under the range shrinks to the rows left
        for (Snap[] cells : kept)
            for (int c = 0; c < cells.length; c++)
                if (cells[c] != null && cells[c].type() == CellType.FORMULA)
                    cells[c] = new Snap(CellType.FORMULA, followMoves(s, sh, (String) cells[c].value(), moved, r0, r1, c0, c1), cells[c].style());
        for (Row row : sh) {
            if (row.getRowNum() >= r0 && row.getRowNum() <= r1) {
                for (Cell x : row) if ((x.getColumnIndex() < c0 || x.getColumnIndex() > c1) && x.getCellType() == CellType.FORMULA)
                    x.setCellFormula(followMoves(s, sh, x.getCellFormula(), moved, r0, r1, c0, c1));
            } else for (Cell x : row) if (x.getCellType() == CellType.FORMULA) x.setCellFormula(followMoves(s, sh, x.getCellFormula(), moved, r0, r1, c0, c1));
        }
        for (int i = 0; i <= r1 - r0; i++) {
            Snap[] cells = i < kept.size() ? kept.get(i) : null;
            Row row = sh.getRow(r0 + i);
            if (cells == null && row == null) continue;
            if (row == null) row = sh.createRow(r0 + i);
            for (int c = c0; c <= c1; c++) restore(cells == null ? null : cells[c - c0], row, c);
        }
        return out("count", n(total - kept.size()), "remaining", n(kept.size()));
    }

    @Action(id = "autofit_columns", name = "Autofit columns", category = "Rows and columns",
            description = "Make columns just wide enough for their contents, like double-clicking a column border in Excel.",
            panel = "(Columns: Every used column = / Chosen columns = column, count) | sheet, session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of columns resized.")
    public Map<String, Object> autofitColumns(ActionContext ctx,
            @Input(name = "column", required = false, example = "A", description = "Letter or 1-based number of the first column; every used column when empty.") Object column,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, visibleWhen = "column!=", description = "How many columns from the first one.") int count,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        boolean all = column == null || Values.text(column).isBlank();
        int first = all ? 0 : columnIndex(column), last = all ? lastCol(sh) : first + count(count) - 1;
        try {
            for (int c = first; c <= last; c++) sh.autoSizeColumn(c, sh.getNumMergedRegions() > 0);
        } catch (RuntimeException | Error e) {  // AWT font measuring is missing on some headless servers
            throw new ActionException("EXCEL.AUTOFIT_FAILED", "Cannot measure the text to fit the columns: " + e.getMessage(),
                    "On a Linux server install a font package (for example fontconfig and dejavu fonts), or set widths with set_column_width.");
        }
        return out("count", n(Math.max(0, last - first + 1)));
    }

    @Action(id = "set_column_width", name = "Set column width", category = "Rows and columns",
            description = "Set the width of one or more columns, in characters as Excel shows it.",
            panel = "column, count, width | sheet, session")
    public Map<String, Object> setColumnWidth(ActionContext ctx,
            @Input(name = "column", example = "B", description = "Column letter or 1-based number of the first column.") Object column,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many columns.") int count,
            @Input(name = "width", type = OoaType.NUMBER, example = "20", min = 0, max = 255, description = "Width in characters (Excel's default is 8.43); 0 hides the columns.") double width,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        if (width < 0 || width > 255) throw new ActionException("EXCEL.BAD_SIZE", "Width " + width + " is out of range", "Use a width from 0 to 255 characters.");
        Sheet sh = sheet(session(ctx, session), sheet);
        // Excel's own width unit: characters of the default font's widest digit (7 px) plus 5 px of padding
        int units = width == 0 ? 0 : (int) Math.min(255 * 256, Math.floor((width * 7 + 5) / 7 * 256));
        for (int c = columnIndex(column), e = c + count(count); c < e; c++) sh.setColumnWidth(c, units);
        return Map.of();
    }

    @Action(id = "set_row_height", name = "Set row height", category = "Rows and columns",
            description = "Set the height of one or more rows, in points as Excel shows it.",
            panel = "row, count, height | sheet, session")
    public Map<String, Object> setRowHeight(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, min = 1, description = "1-based number of the first row.") int row,
            @Input(name = "count", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "How many rows.") int count,
            @Input(name = "height", type = OoaType.NUMBER, example = "30", min = 0, max = 409, description = "Height in points (Excel's default is 15); 0 hides the rows.") double height,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        if (height < 0 || height > 409) throw new ActionException("EXCEL.BAD_SIZE", "Height " + height + " is out of range", "Use a height from 0 to 409 points.");
        Sheet sh = sheet(session(ctx, session), sheet);
        for (int r = rowIndex(row), e = r + count(count); r < e; r++) row(sh, r).setHeightInPoints((float) height);
        return Map.of();
    }

    public Map<String, Object> rowCount(ActionContext ctx, String sheet, String session) { return rowCount(ctx, sheet, session, "non_empty"); }

    public Map<String, Object> rowCount(ActionContext ctx, String sheet, String session, String mode) { return rowCount(ctx, sheet, session, mode, null); }

    @Action(id = "row_count", name = "Get number of rows", category = "Rows and columns", idempotent = true,
            description = "Count the rows that hold data, or all rows of the used area, and report the number of the last used row.",
            panel = "(Sheet: The active sheet = / By name = sheet / By position = index), mode | session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Rows with at least one non-empty cell, or all rows of the used area.")
    @Output(name = "last_row", type = OoaType.NUMBER, description = "1-based number of the last row with data; 0 when the sheet is empty.")
    public Map<String, Object> rowCount(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "mode", type = OoaType.STRING, required = false, defaultValue = "\"non_empty\"", enumValues = {"non_empty", "all"},
                    description = "non_empty counts rows holding data; all counts every row from the first to the last used row, empty ones included.") String mode,
            @Input(name = "index", type = OoaType.NUMBER, required = false, min = 1, description = D_INDEX) Integer index) {
        WorkbookSession ws = session(ctx, session);
        Sheet sh = index != null ? sheetByNameOrIndex(ws, null, index) : sheet(ws, sheet);
        int count = 0, first = -1, last = 0;
        for (Row r : sh) if (!blankRow(r)) { count++; if (first < 0) first = r.getRowNum(); last = Math.max(last, r.getRowNum() + 1); }
        if ("all".equalsIgnoreCase(mode)) count = first < 0 ? 0 : last - first;
        return out("count", n(count), "last_row", n(last));
    }

    public Map<String, Object> getTableRange(ActionContext ctx, String sheet, String session) { return getTableRange(ctx, sheet, session, null, true); }

    public Map<String, Object> getTableRange(ActionContext ctx, String sheet, String session, String tableName, boolean includeHeader) {
        return getTableRange(ctx, sheet, session, tableName, includeHeader, true);
    }

    /** Pivot tables of a sheet as {name, first row, first column, last row, last column} (0-based), from their location. */
    static List<Object[]> pivotAreas(Sheet sh) {
        List<Object[]> out = new ArrayList<>();
        if (!(sh instanceof XSSFSheet xs)) return out;
        for (org.apache.poi.xssf.usermodel.XSSFPivotTable p : xs.getPivotTables()) {
            var def = p.getCTPivotTableDefinition();
            if (def == null || def.getLocation() == null || def.getLocation().getRef() == null) continue;
            org.apache.poi.ss.util.CellRangeAddress a = org.apache.poi.ss.util.CellRangeAddress.valueOf(def.getLocation().getRef());
            // the location excludes the page (report filter) fields shown above the pivot: one row each plus a blank row
            int pages = def.getPageFields() == null ? 0 : (int) def.getPageFields().getCount();
            int top = pages > 0 ? Math.max(0, a.getFirstRow() - pages - 1) : a.getFirstRow();
            out.add(new Object[]{def.getName(), top, a.getFirstColumn(), a.getLastRow(), a.getLastColumn()});
        }
        return out;
    }

    @Action(id = "get_table_range", name = "Get table range", category = "Cells", idempotent = true,
            description = "Return the address of the smallest rectangle holding all data on the sheet (including pivot tables), or of a named Excel table or pivot table, e.g. A1:D20.",
            panel = "table, include_header, include_pivot_tables | sheet, session")
    @Output(name = "range", type = OoaType.STRING, description = "Used range address; empty when the sheet is empty.")
    @Output(name = "rows", type = OoaType.NUMBER, description = "Number of rows in the range.")
    @Output(name = "columns", type = OoaType.NUMBER, description = "Number of columns in the range.")
    public Map<String, Object> getTableRange(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "table", type = OoaType.STRING, required = false, description = "Excel table or pivot table name, e.g. Table1 or PivotTable1; the sheet's used area when empty.") String tableName,
            @Input(name = "include_header", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "For an Excel table, include its header row in the range.") boolean includeHeader,
            @Input(name = "include_pivot_tables", type = OoaType.BOOLEAN, required = false, defaultValue = "true",
                    description = "Count the whole area of the sheet's pivot tables (with their filter fields) as data, even cells Excel has not filled in yet.") boolean includePivots) {
        WorkbookSession s = session(ctx, session);
        if (tableName != null && !tableName.isBlank()) {
            XSSFWorkbook wb = xlsx(s, "Excel tables");
            for (int i = 0; i < wb.getNumberOfSheets(); i++)
                for (Object[] p : pivotAreas(wb.getSheetAt(i)))
                    if (String.valueOf(p[0]).equalsIgnoreCase(tableName.trim())) {
                        int pr0 = (int) p[1], pc0 = (int) p[2], pr1 = (int) p[3], pc1 = (int) p[4];
                        return out("range", addr(pr0, pc0) + ":" + addr(pr1, pc1), "rows", n(pr1 - pr0 + 1), "columns", n(pc1 - pc0 + 1));
                    }
            XSSFTable t = table(wb, tableName);
            CellReference a = t.getStartCellReference(), b = t.getEndCellReference();
            int r0 = a.getRow() + (includeHeader ? 0 : Math.max(0, t.getHeaderRowCount()));
            return out("range", addr(r0, a.getCol()) + ":" + addr(b.getRow(), b.getCol()), "rows", n(b.getRow() - r0 + 1), "columns", n(b.getCol() - a.getCol() + 1));
        }
        Sheet sh = sheet(s, sheet);
        int r0 = Integer.MAX_VALUE, r1 = -1, c0 = Integer.MAX_VALUE, c1 = -1;
        for (Row r : sh) for (Cell c : r) if (!blank(c)) {
            r0 = Math.min(r0, r.getRowNum()); r1 = Math.max(r1, r.getRowNum());
            c0 = Math.min(c0, c.getColumnIndex()); c1 = Math.max(c1, c.getColumnIndex());
        }
        if (includePivots) for (Object[] p : pivotAreas(sh)) {
            r0 = Math.min(r0, (int) p[1]); c0 = Math.min(c0, (int) p[2]);
            r1 = Math.max(r1, (int) p[3]); c1 = Math.max(c1, (int) p[4]);
        }
        if (r1 < 0) return out("range", "", "rows", n(0), "columns", n(0));
        return out("range", addr(r0, c0) + ":" + addr(r1, c1), "rows", n(r1 - r0 + 1), "columns", n(c1 - c0 + 1));
    }

    private static final String D_DIRECTION = "down or up searches the column, right or left searches the row.";

    /** Walks from a cell in a direction until an empty cell; returns {row, col} or null when the sheet edge is reached. */
    private static int[] nextEmpty(Sheet sh, String from, String direction) {
        CellReference ref = new CellReference(from.toUpperCase(Locale.ROOT));
        int r = ref.getRow(), c = ref.getCol();
        String d = direction == null ? "down" : direction.toLowerCase(Locale.ROOT);
        if (!List.of("down", "up", "right", "left").contains(d))
            throw new ActionException("EXCEL.BAD_DIRECTION", "Direction must be down, up, right or left, not '" + direction + "'", "Use down, up, right or left.");
        while (true) {
            Row row = sh.getRow(r);
            if (blank(row == null ? null : row.getCell(c))) return new int[]{r, c};
            switch (d) { case "right" -> c++; case "left" -> c--; case "up" -> r--; default -> r++; }
            if (r < 0 || c < 0) return null;
        }
    }

    @Action(id = "find_next_empty_cell", name = "Find next empty cell", category = "Cells", idempotent = true,
            description = "Starting from a cell, walk along its column or row in a direction and return the first empty cell.",
            panel = "direction, (Start from: The active cell = / A specific cell = start_cell) | sheet, session")
    @Output(name = "cell", type = OoaType.STRING, description = "Address of the first empty cell, e.g. A12.")
    @Output(name = "row", type = OoaType.NUMBER, description = "1-based row number of that cell.")
    @Output(name = "column", type = OoaType.NUMBER, description = "1-based column number of that cell.")
    public Map<String, Object> findNextEmptyCell(ActionContext ctx,
            @Input(name = "start_cell", type = OoaType.STRING, required = false, pattern = CELL, description = "Where to start; the cell chosen by go_to_cell, or A1, when empty.") String start,
            @Input(name = "direction", type = OoaType.STRING, required = false, defaultValue = "\"down\"", enumValues = {"down", "right", "up", "left"}, description = D_DIRECTION) String direction,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        String from = start != null && !start.isBlank() ? start : s.selection != null ? s.selection.split(":")[0] : "A1";
        int[] rc = nextEmpty(sh, from, direction);
        if (rc == null) throw new ActionException("EXCEL.NO_EMPTY_CELL", "No empty cell before the edge of the sheet", "Start from another cell or search in the other direction.");
        return out("cell", addr(rc[0], rc[1]), "row", n(rc[0] + 1), "column", n(rc[1] + 1));
    }

    @Action(id = "go_to_next_empty_cell", name = "Go to next empty cell", category = "Cells",
            description = "Starting from a cell, walk along its column or row to the first empty cell and make that cell the active cell.",
            panel = "(Start from: The active cell = / A specific cell = start_cell), direction | sheet, session")
    @Output(name = "cell", type = OoaType.STRING, description = "Address of the cell that is now active.")
    public Map<String, Object> goToNextEmptyCell(ActionContext ctx,
            @Input(name = "start_cell", type = OoaType.STRING, required = false, pattern = CELL, description = "Where to start; the active cell when empty.") String start,
            @Input(name = "direction", type = OoaType.STRING, required = false, defaultValue = "\"down\"", enumValues = {"down", "right", "up", "left"}, description = D_DIRECTION) String direction,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        int[] rc = nextEmpty(sh, cellOrActive(sh, start), direction);
        if (rc == null) throw new ActionException("EXCEL.NO_EMPTY_CELL", "No empty cell before the edge of the sheet", "Start from another cell or search in the other direction.");
        String cell = addr(rc[0], rc[1]);
        select(ctx, session, sh.getSheetName(), cell);
        return out("cell", cell);
    }

    public Map<String, Object> goToCell(ActionContext ctx, String address, String sheet, String session) { return goToCell(ctx, address, sheet, session, "none"); }

    @Action(id = "go_to_cell", name = "Go to cell", category = "Cells",
            description = "Make a cell the active cell, or move the active cell one step or to the start or end of its row or column, and remember it for later steps.",
            panel = "(Go to: A specific cell = cell, sheet / A cell next to the active cell = move) | session")
    @Output(name = "cell", type = OoaType.STRING, description = "Address of the cell that is now active.")
    public Map<String, Object> goToCell(ActionContext ctx,
            @Input(name = "cell", type = OoaType.STRING, required = false, pattern = CELL, example = "B7", description = "Cell address; the active cell when empty.") String address,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "move", type = OoaType.STRING, required = false, defaultValue = "\"none\"",
                    enumValues = {"none", "left", "right", "up", "down", "row_start", "row_end", "column_start", "column_end"},
                    description = "Move from the cell: one cell left, right, up or down, or to the first or last used cell of its row or column; none stays on it.") String move) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        CellReference ref = new CellReference(cellOrActive(sh, address).toUpperCase(Locale.ROOT));
        int r = ref.getRow(), c = ref.getCol();
        String m = move == null ? "none" : move.toLowerCase(Locale.ROOT);
        switch (m) {
            case "none" -> { }
            case "left" -> c--;
            case "right" -> c++;
            case "up" -> r--;
            case "down" -> r++;
            case "row_start" -> c = 0;
            case "row_end" -> { Row row = sh.getRow(r); c = 0; if (row != null) for (Cell x : row) if (!blank(x)) c = Math.max(c, x.getColumnIndex()); }
            case "column_start" -> r = 0;
            case "column_end" -> { r = 0; for (Row row : sh) if (!blank(row.getCell(c))) r = Math.max(r, row.getRowNum()); }
            default -> throw new ActionException("EXCEL.BAD_MOVE", "Unknown move '" + move + "'", "Use none, left, right, up, down, row_start, row_end, column_start or column_end.");
        }
        if (r < 0 || c < 0) throw new ActionException("EXCEL.BAD_MOVE", "The move goes past the edge of the sheet", "Start from another cell.");
        String cell = addr(r, c);
        select(ctx, session, sh.getSheetName(), cell);
        return out("cell", cell);
    }

    public Map<String, Object> selectRange(ActionContext ctx, String range, String sheet, String session) { return selectRange(ctx, range, sheet, session, "range", null, null); }

    private static final java.util.regex.Pattern ROWS = java.util.regex.Pattern.compile("^\\s*(\\d+)\\s*(?::\\s*(\\d+)\\s*)?$");
    private static final java.util.regex.Pattern COLS = java.util.regex.Pattern.compile("^\\s*([A-Za-z]{1,3}|\\d+)\\s*(?::\\s*([A-Za-z]{1,3}|\\d+)\\s*)?$");

    @Action(id = "select_range", name = "Select range", category = "Cells",
            description = "Select a range, whole rows, whole columns (given, or those of the active cell) or the whole sheet; later steps see it as the current selection and its top-left cell becomes active.",
            panel = "select, range, rows, columns | sheet, session")
    @Output(name = "range", type = OoaType.STRING, description = "The address that is now selected, e.g. A3:XFD5 for rows 3 to 5.")
    public Map<String, Object> selectRange(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, example = "A1:D20", visibleWhen = "select=range", description = "Range address.") String range,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "select", type = OoaType.STRING, required = false, defaultValue = "\"range\"", enumValues = {"range", "rows", "columns", "whole_sheet"},
                    description = "What to select: a range, whole rows, whole columns, or every cell of the sheet.") String select,
            @Input(name = "rows", type = OoaType.STRING, required = false, example = "3:5", visibleWhen = "select=rows",
                    description = "Row number or rows such as 3:5; the active cell's row when empty.") String rows,
            @Input(name = "columns", type = OoaType.STRING, required = false, example = "C:E", visibleWhen = "select=columns",
                    description = "Column letter, number or columns such as C:E; the active cell's column when empty.") String columns) {
        String what = select == null || select.isBlank() ? "range" : select.trim().toLowerCase(Locale.ROOT);
        SpreadsheetVersion v = session(ctx, session).wb.getSpreadsheetVersion();
        String lastCol = CellReference.convertNumToColString(v.getLastColumnIndex());
        int lastRow = v.getLastRowIndex() + 1;
        String address = switch (what) {
            case "range" -> {
                if (range == null || range.isBlank()) throw new ActionException("EXCEL.BAD_RANGE", "No range was given", "Give a range such as A1:D20, or choose rows, columns or the whole sheet.");
                yield range.toUpperCase(Locale.ROOT);
            }
            case "rows" -> {
                int a, b;
                if (rows == null || rows.isBlank()) a = b = activeRef(ctx, session, sheet).getRow() + 1;
                else {
                    var m = ROWS.matcher(rows);
                    if (!m.matches()) throw new ActionException("EXCEL.BAD_ROW", "'" + rows + "' is not a row or rows", "Write a row number such as 3, or rows such as 3:5.");
                    a = Integer.parseInt(m.group(1)); b = m.group(2) == null ? a : Integer.parseInt(m.group(2));
                }
                rowIndex(a); rowIndex(b);
                yield "A" + Math.min(a, b) + ":" + lastCol + Math.max(a, b);
            }
            case "columns" -> {
                int a, b;
                if (columns == null || columns.isBlank()) a = b = activeRef(ctx, session, sheet).getCol();
                else {
                    var m = COLS.matcher(columns);
                    if (!m.matches()) throw new ActionException("EXCEL.BAD_COLUMN", "'" + columns + "' is not a column or columns", "Write a column such as C, or columns such as C:E.");
                    a = columnIndex(m.group(1)); b = m.group(2) == null ? a : columnIndex(m.group(2));
                }
                yield CellReference.convertNumToColString(Math.min(a, b)) + "1:" + CellReference.convertNumToColString(Math.max(a, b)) + lastRow;
            }
            case "whole_sheet" -> "A1:" + lastCol + lastRow;
            default -> throw new ActionException("EXCEL.BAD_OPTION", "select must be range, rows, columns or whole_sheet, not '" + select + "'", "Pick range, rows, columns or whole_sheet.");
        };
        select(ctx, session, sheet, address);
        return out("range", address);
    }

    private Map<String, Object> select(ActionContext ctx, String session, String sheet, String range) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        AreaReference a = area(s, range);
        activate(s, s.wb.getSheetIndex(sh));
        sh.setActiveCell(new CellAddress(a.getFirstCell().getRow(), a.getFirstCell().getCol()));
        s.selection = range;
        return Map.of();
    }

    public Map<String, Object> cellAddress(ActionContext ctx, int row, Object column) { return cellAddress(ctx, (Integer) row, column, null, null, null, null); }

    /** The active cell of the step's workbook session (the cell chosen by go_to_cell or select_range, else the saved one). */
    private static CellReference activeRef(ActionContext ctx, String session, String sheet) {
        Sheet sh = sheet(session(ctx, session), sheet);
        return new CellReference(activeCell(sh));
    }

    @Action(id = "cell_address", name = "Get cell address", category = "Addresses", idempotent = true,
            description = "Give the address (such as B7) of the active cell, of a row and column, or of the cell some rows below a column title.",
            panel = "(Cell: The active cell = / A row and column = column, row / Below a column title = header, offset) | sheet, session")
    @Output(name = "cell", type = OoaType.STRING, description = "Cell address.")
    public Map<String, Object> cellAddress(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, required = false, min = 1, description = "1-based row number.") Integer row,
            @Input(name = "column", required = false, description = "1-based column number or column letters.") Object column,
            @Input(name = "header", type = OoaType.STRING, required = false, example = "First name",
                    description = "Column title to look for in the sheet's first used row (not case-sensitive).") String header,
            @Input(name = "offset", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 0, visibleWhen = "header!=",
                    description = "How many cells below the title: 1 is the first cell under it.") Integer offset,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session; used for the active cell and a column title.") String session) {
        if (header != null && !header.isBlank()) {
            WorkbookSession s = session(ctx, session);
            Sheet sh = sheet(s, sheet);
            FormulaEvaluator ev = evaluator(s);
            List<String> titles = new ArrayList<>();
            for (Row r : sh) {
                if (blankRow(r)) continue;
                for (Cell c : r) {
                    Object v = read(c, ev);
                    if (v == null) continue;
                    titles.add(Values.text(v).trim());
                    if (Values.text(v).trim().equalsIgnoreCase(header.trim())) return out("cell", addr(r.getRowNum() + (offset == null ? 1 : offset), c.getColumnIndex()));
                }
                throw new ActionException("EXCEL.BAD_COLUMN", "There is no column titled '" + header + "' in row " + (r.getRowNum() + 1), "Column titles: " + String.join(", ", titles) + ".");
            }
            throw new ActionException("EXCEL.BAD_COLUMN", "The sheet is empty, so it has no column titled '" + header + "'", "Check the sheet name.");
        }
        boolean hasRow = row != null, hasCol = column != null && !Values.text(column).isBlank();
        if (!hasRow && !hasCol) return out("cell", activeRef(ctx, session, sheet).formatAsString(false));
        if (!hasRow || !hasCol) throw new ActionException("EXCEL.BAD_CELL", "Give both the row and the column", "Fill in both, or leave both empty for the active cell.");
        return out("cell", addr(rowIndex(row), columnIndex(column)));
    }

    public Map<String, Object> columnName(ActionContext ctx, int column) { return columnName(ctx, (Integer) column, null, null, null); }

    @Action(id = "column_name", name = "Get column name", category = "Addresses", idempotent = true,
            description = "Give the letters of a column, from its number (28 becomes AB), from a cell, or of the active cell.",
            panel = "(Column of: A column number = column / A cell = cell / The active cell = ) | sheet, session")
    @Output(name = "name", type = OoaType.STRING, description = "Column letters.")
    public Map<String, Object> columnName(ActionContext ctx,
            @Input(name = "column", type = OoaType.NUMBER, required = false, min = 1, max = 16384, description = "1-based column number.") Integer column,
            @Input(name = "cell", type = OoaType.STRING, required = false, pattern = CELL, example = "B7", description = "Cell address whose column is wanted.") String cell,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session; used for the active cell.") String session) {
        if (column != null) return out("name", CellReference.convertNumToColString(checkCol(column)));
        CellReference r = cell != null && !cell.isBlank() ? new CellReference(cell.toUpperCase(Locale.ROOT)) : activeRef(ctx, session, sheet);
        return out("name", CellReference.convertNumToColString(r.getCol()));
    }

    public Map<String, Object> rowNumber(ActionContext ctx, String address) { return rowNumber(ctx, address, null, null); }

    @Action(id = "row_number", name = "Get row and column number", category = "Addresses", idempotent = true,
            description = "Split a cell address such as B7, or the active cell, into its row and column numbers.",
            panel = "(Cell: The active cell = / A specific cell = cell) | sheet, session")
    @Output(name = "row", type = OoaType.NUMBER, description = "1-based row number.")
    @Output(name = "column", type = OoaType.NUMBER, description = "1-based column number.")
    @Output(name = "column_name", type = OoaType.STRING, description = "Column letters.")
    public Map<String, Object> rowNumber(ActionContext ctx,
            @Input(name = "cell", type = OoaType.STRING, required = false, pattern = CELL, example = "B7", description = "Cell address; the active cell when empty.") String address,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session; used for the active cell.") String session) {
        CellReference r = address != null && !address.isBlank() ? new CellReference(address.toUpperCase(Locale.ROOT)) : activeRef(ctx, session, sheet);
        return out("row", n(r.getRow() + 1), "column", n(r.getCol() + 1), "column_name", CellReference.convertNumToColString(r.getCol()));
    }

    // ------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------

    @Action(id = "read_formula", name = "Read cell formula", category = "Cells", idempotent = true,
            description = "Return the formula a cell (or the active cell) holds, or an empty text when it holds a plain value.",
            panel = "(Cell: The active cell = / A specific cell = cell) | sheet, session")
    @Output(name = "formula", type = OoaType.STRING, description = "Formula starting with =, or empty.")
    @Output(name = "has_formula", type = OoaType.BOOLEAN, description = "True when the cell holds a formula.")
    public Map<String, Object> readFormula(ActionContext ctx,
            @Input(name = "cell", type = OoaType.STRING, required = false, pattern = CELL, example = "C11", description = "Cell address; the active cell (set by go_to_cell) when empty.") String address,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        Cell c = cell(sh, cellOrActive(sh, address), false);
        boolean f = c != null && c.getCellType() == CellType.FORMULA;
        return out("formula", f ? "=" + c.getCellFormula() : "", "has_formula", f);
    }

    public Map<String, Object> readColumn(ActionContext ctx, Object column, int startRow, String sheet, String session) {
        return readColumn(ctx, column, startRow, sheet, session, null, "value", null);
    }

    @Action(id = "read_column", name = "Read column", category = "Cells", idempotent = true,
            description = "Read the values of one column, from the active cell or a start row down to an end row or the last used row.",
            panel = "(Start at: The active cell = / A column = column, start_row), end_row, read_as | header_row, sheet, session")
    @Output(name = "values", type = OoaType.LIST, description = "Cell values from top to bottom; empty cells are null.")
    public Map<String, Object> readColumn(ActionContext ctx,
            @Input(name = "column", required = false, example = "B", description = "Column letter, 1-based number or header name (looked up in header_row); empty starts at the active cell and reads down its column.") Object column,
            @Input(name = "start_row", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, description = "1-based row to start from, e.g. 2 to skip a header.") int startRow,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "end_row", type = OoaType.NUMBER, required = false, min = 1, description = "1-based last row to read; the last used row when empty.") Integer endRow,
            @Input(name = "read_as", type = OoaType.STRING, required = false, defaultValue = "\"value\"", enumValues = {"value", "text"}, description = D_READ_AS) String readAs,
            @Input(name = "header_row", type = OoaType.NUMBER, required = false, min = 1,
                    description = "Row with the column names. A column given by name is looked up here (row 1 when empty), and reading starts below this row.") Integer headerRow) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        FormulaEvaluator ev = evaluator(s);
        DataFormatter fmt = new DataFormatter();
        if (column == null || Values.text(column).isBlank()) {   // from the active cell down its column
            CellReference a = new CellReference(activeCell(sh));
            column = a.getCol() + 1;
            startRow = a.getRow() + 1;
            headerRow = null;
        }
        int first = rowIndex(startRow);
        int c = -1;
        String t = Values.text(column).trim();
        boolean plain = column instanceof Number || t.matches("\\d+|[A-Za-z]{1,3}");
        if (!plain || headerRow != null) {
            // a header name (like filter and sort accept): an exact header match wins over a 1-3 letter column name
            int h = rowIndex(headerRow == null ? 1 : headerRow);
            Row hr = sh.getRow(h);
            List<String> names = new ArrayList<>();
            if (hr != null) for (Cell cell : hr) {
                Object v = read(cell, ev);
                if (v == null) continue;
                names.add(Values.text(v).trim());
                if (c < 0 && Values.text(v).trim().equalsIgnoreCase(t)) c = cell.getColumnIndex();
            }
            if (c >= 0) first = Math.max(first, h + 1);
            else if (!plain) throw new ActionException("EXCEL.BAD_COLUMN", "There is no column named '" + t + "' in row " + (h + 1),
                    names.isEmpty() ? "Row " + (h + 1) + " is empty; set header_row to the row with the column names." : "Column names in row " + (h + 1) + ": " + String.join(", ", names) + ".");
        }
        if (c < 0) c = columnIndex(column);
        int last = endRow == null ? sh.getLastRowNum() : rowIndex(endRow);
        List<Object> vals = new ArrayList<>();
        for (int r = first; r <= last; r++) { Row row = sh.getRow(r); vals.add(row == null ? null : read(row.getCell(c), ev, readAs, fmt)); }
        if (endRow == null) while (!vals.isEmpty() && vals.get(vals.size() - 1) == null) vals.remove(vals.size() - 1);
        return out("values", vals);
    }

    public Map<String, Object> readRow(ActionContext ctx, int row, Object startColumn, String sheet, String session) {
        return readRow(ctx, row, startColumn, sheet, session, null, "value");
    }

    public Map<String, Object> readRow(ActionContext ctx, int row, Object startColumn, String sheet, String session, Object endColumn, String readAs) {
        return readRow(ctx, (Integer) row, startColumn, sheet, session, endColumn, readAs);
    }

    @Action(id = "read_row", name = "Read row", category = "Cells", idempotent = true,
            description = "Read the values of one row, from the active cell or a start column to an end column or the last used cell.",
            panel = "(Start at: The active cell = / A row = row, start_column), end_column, read_as | sheet, session")
    @Output(name = "values", type = OoaType.LIST, description = "Cell values from left to right; empty cells are null.")
    public Map<String, Object> readRow(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, required = false, min = 1, description = "1-based row number; empty starts at the active cell and reads along its row.") Integer row,
            @Input(name = "start_column", required = false, defaultValue = "\"A\"", description = "Column letter or 1-based number to start from.") Object startColumn,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "end_column", required = false, description = "Column letter or 1-based number of the last column to read; the last used cell when empty.") Object endColumn,
            @Input(name = "read_as", type = OoaType.STRING, required = false, defaultValue = "\"value\"", enumValues = {"value", "text"}, description = D_READ_AS) String readAs) {
        WorkbookSession s = session(ctx, session);
        if (row == null) {   // from the active cell along its row
            CellReference a = new CellReference(activeCell(sheet(s, sheet)));
            row = a.getRow() + 1;
            startColumn = a.getCol() + 1;
        }
        Row r = sheet(s, sheet).getRow(rowIndex(row));
        FormulaEvaluator ev = evaluator(s);
        DataFormatter fmt = new DataFormatter();
        boolean fixedEnd = endColumn != null && !Values.text(endColumn).isBlank();
        int end = fixedEnd ? columnIndex(endColumn) : r == null ? -1 : r.getLastCellNum() - 1;
        List<Object> vals = new ArrayList<>();
        for (int c = columnIndex(startColumn == null ? "A" : startColumn); c <= end; c++) vals.add(r == null ? null : read(r.getCell(c), ev, readAs, fmt));
        if (!fixedEnd) while (!vals.isEmpty() && vals.get(vals.size() - 1) == null) vals.remove(vals.size() - 1);
        return out("values", vals);
    }

    // ------------------------------------------------------------------------------------------------
    // Colours
    // ------------------------------------------------------------------------------------------------

    private static String hex(XSSFColor c) {
        if (c == null) return "";
        byte[] rgb = c.getRGBWithTint();
        if (rgb == null) rgb = c.getRGB();
        if (rgb == null) return "";
        return String.format("#%02X%02X%02X", rgb[rgb.length - 3] & 0xff, rgb[rgb.length - 2] & 0xff, rgb[rgb.length - 1] & 0xff);
    }

    /** Colour names people type, with Excel's standard palette values. */
    static final Map<String, String> COLOR_NAMES = Map.ofEntries(
            Map.entry("black", "000000"), Map.entry("white", "FFFFFF"), Map.entry("red", "FF0000"), Map.entry("green", "00B050"),
            Map.entry("blue", "0070C0"), Map.entry("yellow", "FFFF00"), Map.entry("orange", "FFC000"), Map.entry("purple", "7030A0"),
            Map.entry("gray", "808080"), Map.entry("grey", "808080"), Map.entry("pink", "FFC0CB"), Map.entry("brown", "996633"),
            Map.entry("cyan", "00FFFF"), Map.entry("magenta", "FF00FF"), Map.entry("lime", "00FF00"), Map.entry("navy", "002060"),
            Map.entry("teal", "008080"), Map.entry("maroon", "800000"), Map.entry("olive", "808000"), Map.entry("silver", "C0C0C0"),
            Map.entry("gold", "FFD700"), Map.entry("lightgray", "D9D9D9"), Map.entry("lightgrey", "D9D9D9"), Map.entry("darkgray", "595959"),
            Map.entry("darkgrey", "595959"), Map.entry("lightblue", "BDD7EE"), Map.entry("lightgreen", "C6EFCE"), Map.entry("lightyellow", "FFFFCC"),
            Map.entry("lightred", "FFC7CE"), Map.entry("darkblue", "002060"), Map.entry("darkgreen", "006100"), Map.entry("darkred", "C00000"));

    static XSSFColor parseColor(String colour) {
        String t = colour == null ? "" : colour.trim();
        String h = t.replace("#", "");
        String named = COLOR_NAMES.get(t.toLowerCase(Locale.ROOT).replaceAll("[\\s_-]", ""));
        if (named != null) h = named;
        else if (h.matches("[0-9A-Fa-f]{3}")) h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
        else if (t.matches("\\d{1,3}\\s*,\\s*\\d{1,3}\\s*,\\s*\\d{1,3}")) {
            String[] p = t.split("\\s*,\\s*");
            int r = Integer.parseInt(p[0]), g = Integer.parseInt(p[1]), b = Integer.parseInt(p[2]);
            if (r < 256 && g < 256 && b < 256) h = String.format("%02X%02X%02X", r, g, b);
        }
        if (!h.matches("[0-9A-Fa-f]{6}"))
            throw new ActionException("EXCEL.BAD_COLOR", "'" + colour + "' is not a colour",
                    "Use a hex colour such as #FFC000, red,green,blue numbers such as 255,192,0, or a name: " + String.join(", ", new TreeSet<>(COLOR_NAMES.keySet())) + ".");
        int v = Integer.parseInt(h, 16);
        return new XSSFColor(new byte[]{(byte) (v >> 16), (byte) (v >> 8), (byte) v}, null);
    }

    public Map<String, Object> getCellColor(ActionContext ctx, String address, String target, String sheet, String session) {
        return getCellColor(ctx, address, target, sheet, session, "hex");
    }

    @Action(id = "get_cell_color", name = "Get cell colour", category = "Formatting", idempotent = true,
            description = "Return a cell's fill colour or font colour as a hex value such as #FFC000, or as red, green and blue numbers.",
            panel = "target, (Cell: The active cell = / A specific cell = cell) | format, sheet, session")
    @Output(name = "color", type = OoaType.STRING, description = "Colour as hex or as R,G,B; empty when the cell has no colour set.")
    public Map<String, Object> getCellColor(ActionContext ctx,
            @Input(name = "cell", type = OoaType.STRING, required = false, pattern = CELL, example = "B2", description = "Cell address; the active cell when empty.") String address,
            @Input(name = "target", type = OoaType.STRING, required = false, defaultValue = "\"fill\"", enumValues = {"fill", "font"}, description = "fill for the background, font for the text colour.") String target,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "format", type = OoaType.STRING, required = false, defaultValue = "\"hex\"", enumValues = {"hex", "rgb"},
                    description = "hex gives #RRGGBB; rgb gives three numbers separated by commas, e.g. 255,192,0.") String format) {
        WorkbookSession s = session(ctx, session);
        XSSFWorkbook wb = xlsx(s, "Cell colours");
        Sheet sh = sheet(s, sheet);
        Cell c = cell(sh, cellOrActive(sh, address), false);
        if (c == null) return out("color", "");
        XSSFCellStyle st = (XSSFCellStyle) c.getCellStyle();
        String h;
        if ("font".equalsIgnoreCase(target)) h = hex(wb.getFontAt(st.getFontIndex()).getXSSFColor());
        else h = st.getFillPattern() == FillPatternType.NO_FILL ? "" : hex(st.getFillForegroundXSSFColor());
        if ("rgb".equalsIgnoreCase(format) && !h.isEmpty()) {
            int v = Integer.parseInt(h.substring(1), 16);
            h = ((v >> 16) & 255) + "," + ((v >> 8) & 255) + "," + (v & 255);
        }
        return out("color", h);
    }

    @Action(id = "set_cell_color", name = "Set cell colour", category = "Formatting", description = "Give a cell or range a solid fill colour or a font colour.",
            panel = "range, target, color | sheet, session")
    public Map<String, Object> setCellColor(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, pattern = RANGE, example = "A1:D1", description = "Cell or range to colour.") String range,
            @Input(name = "color", type = OoaType.STRING, example = "#FFC000", description = "Hex colour (#FFC000), red,green,blue numbers (255,192,0) or a colour name such as yellow or light blue.") String colour,
            @Input(name = "target", type = OoaType.STRING, required = false, defaultValue = "\"fill\"", enumValues = {"fill", "font"}, description = "fill for the background, font for the text colour.") String target,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        XSSFWorkbook wb = xlsx(s, "Cell colours");
        Sheet sh = sheet(s, sheet);
        XSSFColor col = parseColor(colour);
        boolean font = "font".equalsIgnoreCase(target);
        Map<Short, XSSFCellStyle> done = new HashMap<>();
        AreaReference a = area(s, range);
        for (CellReference ref : a.getAllReferencedCells()) {
            Cell c = row(sh, ref.getRow()).getCell(ref.getCol(), Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
            XSSFCellStyle old = (XSSFCellStyle) c.getCellStyle();
            XSSFCellStyle st = done.computeIfAbsent(old.getIndex(), k -> {
                XSSFCellStyle ns = wb.createCellStyle();
                ns.cloneStyleFrom(old);
                if (font) {
                    XSSFFont of = wb.getFontAt(old.getFontIndex());
                    XSSFFont nf = wb.createFont();
                    nf.setFontName(of.getFontName()); nf.setFontHeight(of.getFontHeight()); nf.setBold(of.getBold());
                    nf.setItalic(of.getItalic()); nf.setUnderline(of.getUnderline()); nf.setStrikeout(of.getStrikeout());
                    nf.setColor(col);
                    ns.setFont(nf);
                } else {
                    ns.setFillForegroundColor(col);
                    ns.setFillPattern(FillPatternType.SOLID_FOREGROUND);
                }
                return ns;
            });
            c.setCellStyle(st);
        }
        return Map.of();
    }

    @Action(id = "format_cells", name = "Format cells", category = "Formatting",
            description = "Set the number format, font, fill, alignment, wrapping and borders of a range or the selection; only the options given change, the rest of each cell's format stays.",
            panel = "(Cells: The selection or active cell = / A specific range = range), number_format, bold, italic, underline, font_name, font_size, font_color, fill_color, horizontal, vertical, wrap_text, borders | sheet, session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of cells formatted.")
    public Map<String, Object> formatCells(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, example = "B2:D20",
                    description = "Cell or range to format; when empty, the range chosen by select_range or the cell chosen by go_to_cell.") String range,
            @Input(name = "number_format", type = OoaType.STRING, required = false, example = "#,##0.00",
                    description = "Excel number format, e.g. #,##0.00, 0%, dd/mm/yyyy, @ for text or General.") String numberFormat,
            @Input(name = "bold", type = OoaType.BOOLEAN, required = false, description = "Bold on or off; unchanged when empty.") Boolean bold,
            @Input(name = "italic", type = OoaType.BOOLEAN, required = false, description = "Italic on or off; unchanged when empty.") Boolean italic,
            @Input(name = "underline", type = OoaType.BOOLEAN, required = false, description = "Single underline on or off; unchanged when empty.") Boolean underline,
            @Input(name = "font_name", type = OoaType.STRING, required = false, example = "Calibri", description = "Font name; unchanged when empty.") String fontName,
            @Input(name = "font_size", type = OoaType.NUMBER, required = false, min = 1, max = 409, example = "12", description = "Font size in points; unchanged when empty.") Double fontSize,
            @Input(name = "font_color", type = OoaType.STRING, required = false, example = "#C00000",
                    description = "Text colour: hex (#C00000), red,green,blue numbers or a name such as dark red; unchanged when empty. .xlsx only.") String fontColor,
            @Input(name = "fill_color", type = OoaType.STRING, required = false, example = "light yellow",
                    description = "Solid background colour, as for font_color; none removes the fill; unchanged when empty. .xlsx only.") String fillColor,
            @Input(name = "horizontal", type = OoaType.STRING, required = false, enumValues = {"general", "left", "center", "right", "justify"},
                    description = "Horizontal alignment; unchanged when empty.") String horizontal,
            @Input(name = "vertical", type = OoaType.STRING, required = false, enumValues = {"top", "center", "bottom"}, description = "Vertical alignment; unchanged when empty.") String vertical,
            @Input(name = "wrap_text", type = OoaType.BOOLEAN, required = false, description = "Wrap long text onto several lines; unchanged when empty.") Boolean wrapText,
            @Input(name = "borders", type = OoaType.STRING, required = false, enumValues = {"all", "outline", "none"},
                    description = "all draws thin lines around every cell; outline only around the range; none removes the lines; unchanged when empty.") String borders,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Workbook wb = s.wb;
        Sheet sh = sheet(s, sheet);
        boolean hasFontColor = fontColor != null && !fontColor.isBlank(), hasFill = fillColor != null && !fillColor.isBlank();
        if ((hasFontColor || hasFill) && !(wb instanceof XSSFWorkbook)) xlsx(s, "Font and fill colours");
        XSSFColor fc = hasFontColor ? parseColor(fontColor) : null;
        boolean noFill = hasFill && fillColor.trim().equalsIgnoreCase("none");
        XSSFColor bg = hasFill && !noFill ? parseColor(fillColor) : null;
        boolean fontChange = bold != null || italic != null || underline != null || (fontName != null && !fontName.isBlank()) || fontSize != null || fc != null;
        String bd = borders == null || borders.isBlank() ? null : borders.toLowerCase(Locale.ROOT);
        HorizontalAlignment ha = horizontal == null || horizontal.isBlank() ? null : HorizontalAlignment.valueOf(horizontal.toUpperCase(Locale.ROOT));
        VerticalAlignment va = vertical == null || vertical.isBlank() ? null : VerticalAlignment.valueOf(vertical.toUpperCase(Locale.ROOT));
        short fmt = numberFormat == null || numberFormat.isBlank() ? -1 : wb.createDataFormat().getFormat(numberFormat);
        AreaReference a = area(s, range == null || range.isBlank() ? selectionOf(s, sh) : range);
        int r0 = a.getFirstCell().getRow(), r1 = a.getLastCell().getRow(), c0 = a.getFirstCell().getCol(), c1 = a.getLastCell().getCol();
        Map<Integer, Font> fonts = new HashMap<>();
        Map<String, CellStyle> styles = new HashMap<>();
        int count = 0;
        for (int r = r0; r <= r1; r++) {
            Row row = row(sh, r);
            for (int c = c0; c <= c1; c++) {
                Cell cell = row.getCell(c, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
                CellStyle old = cell.getCellStyle();
                // with an outline, the cell's place in the range decides its lines
                String edges = "outline".equals(bd) ? "" + (r == r0 ? 'T' : '-') + (r == r1 ? 'B' : '-') + (c == c0 ? 'L' : '-') + (c == c1 ? 'R' : '-') : "";
                final int rr = r, cc = c;
                CellStyle st = styles.computeIfAbsent(old.getIndex() + "|" + edges, k -> {
                    CellStyle ns = wb.createCellStyle();
                    ns.cloneStyleFrom(old);
                    if (fmt >= 0) ns.setDataFormat(fmt);
                    if (fontChange) ns.setFont(fonts.computeIfAbsent(old.getFontIndex(), fi -> {
                        Font of = wb.getFontAt(fi);
                        Font nf = wb.createFont();
                        nf.setFontName(fontName != null && !fontName.isBlank() ? fontName : of.getFontName());
                        nf.setFontHeight(fontSize != null ? (short) Math.round(fontSize * 20) : of.getFontHeight());
                        nf.setBold(bold != null ? bold : of.getBold());
                        nf.setItalic(italic != null ? italic : of.getItalic());
                        nf.setUnderline(underline != null ? (underline ? Font.U_SINGLE : Font.U_NONE) : of.getUnderline());
                        nf.setStrikeout(of.getStrikeout());
                        if (fc != null) ((XSSFFont) nf).setColor(fc);
                        else if (nf instanceof XSSFFont x && of instanceof XSSFFont ox && ox.getXSSFColor() != null) x.setColor(ox.getXSSFColor());
                        else nf.setColor(of.getColor());
                        return nf;
                    }));
                    if (bg != null) { ((XSSFCellStyle) ns).setFillForegroundColor(bg); ns.setFillPattern(FillPatternType.SOLID_FOREGROUND); }
                    else if (noFill) ns.setFillPattern(FillPatternType.NO_FILL);
                    if (ha != null) ns.setAlignment(ha);
                    if (va != null) ns.setVerticalAlignment(va);
                    if (wrapText != null) ns.setWrapText(wrapText);
                    if (bd != null) {
                        boolean all = bd.equals("all"), none = bd.equals("none");
                        if (all || none) {
                            BorderStyle b = all ? BorderStyle.THIN : BorderStyle.NONE;
                            ns.setBorderTop(b); ns.setBorderBottom(b); ns.setBorderLeft(b); ns.setBorderRight(b);
                        } else {
                            if (rr == r0) ns.setBorderTop(BorderStyle.THIN);
                            if (rr == r1) ns.setBorderBottom(BorderStyle.THIN);
                            if (cc == c0) ns.setBorderLeft(BorderStyle.THIN);
                            if (cc == c1) ns.setBorderRight(BorderStyle.THIN);
                        }
                    }
                    return ns;
                });
                cell.setCellStyle(st);
                count++;
            }
        }
        return out("count", n(count));
    }

    // ------------------------------------------------------------------------------------------------
    // Pivot tables, charts, Excel tables and text to columns (gap G02, 3 Nov 2026)
    // ------------------------------------------------------------------------------------------------

    /** Zero-based column of a field inside the source area, from its header name, letter or sheet column number. */
    private static int fieldColumn(Object field, Row header, FormulaEvaluator ev, int c0, int c1, String what) {
        int k = resolveColumn(field, header, ev);
        if (k < c0 || k > c1)
            throw new ActionException("EXCEL.BAD_COLUMN", what + " '" + Values.text(field) + "' is not a column of the source range", "Use a header name of the source range.");
        return k - c0;
    }

    private static List<Object> listOf(List<Object> l) { return l == null ? List.of() : l; }

    @Action(id = "create_pivot_table", name = "Create pivot table", category = "Pivot tables and charts",
            description = "Create a pivot table from a range with a header row: fields as rows, columns, values (Sum, Count, Average, Max or Min) and filters. Excel fills in the figures when the workbook is opened.",
            panel = "sheet, range, destination_sheet, destination, name, rows, columns, values, filters | session")
    @Output(name = "name", type = OoaType.STRING, description = "Name of the pivot table.")
    @Output(name = "sheet", type = OoaType.STRING, description = "Sheet the pivot table is on.")
    public Map<String, Object> createPivotTable(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, example = "A1:F200",
                    description = "Source range including its header row; the used area of the sheet when empty.") String range,
            @Input(name = "destination", type = OoaType.STRING, required = false, pattern = CELL, defaultValue = "\"A3\"", description = "Top-left cell of the pivot table.") String destination,
            @Input(name = "name", type = OoaType.STRING, required = false, example = "SalesByRegion", description = "Pivot table name; PivotTable1, PivotTable2 … when empty.") String name,
            @Input(name = "rows", type = OoaType.LIST, required = false, example = "[\"Region\"]", description = "Fields shown down the side (header names).") List<Object> rows,
            @Input(name = "columns", type = OoaType.LIST, required = false, example = "[\"Quarter\"]", description = "Fields shown across the top.") List<Object> columns,
            @Input(name = "values", type = OoaType.LIST, example = "[\"Amount\", \"Amount:count\"]",
                    description = "Fields to summarise, each as Field or Field:function, function sum (the default), count, average, max or min.") List<Object> values,
            @Input(name = "filters", type = OoaType.LIST, required = false, example = "[\"Year\"]", description = "Fields offered as report filters above the table.") List<Object> filters,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet with the source data; active sheet when empty.") String sheet,
            @Input(name = "destination_sheet", type = OoaType.STRING, required = false, example = "Pivot",
                    description = "Sheet to put the pivot table on; created when it does not exist; a new sheet named Pivot when empty.") String destinationSheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        XSSFWorkbook wb = xlsx(s, "Pivot tables");
        XSSFSheet src = (XSSFSheet) sheet(s, sheet);
        String rg = range;
        if (rg == null || rg.isBlank()) rg = (String) getTableRange(ctx, src.getSheetName(), session).get("range");
        if (rg == null || rg.isEmpty()) throw new ActionException("EXCEL.EMPTY", "The source sheet has no data", "Write the data first or give a range.");
        AreaReference a = area(s, rg);
        int hr = a.getFirstCell().getRow(), c0 = a.getFirstCell().getCol(), c1 = a.getLastCell().getCol();
        if (a.getLastCell().getRow() <= hr) throw new ActionException("EXCEL.BAD_RANGE", "The source range needs a header row and at least one data row", "Give a range such as A1:F200.");
        Row header = src.getRow(hr);
        FormulaEvaluator ev = evaluator(s);
        Set<String> heads = new HashSet<>();
        for (int c = c0; c <= c1; c++) {
            Object h = header == null ? null : read(header.getCell(c), ev);
            if (h == null || Values.text(h).isBlank())
                throw new ActionException("EXCEL.BAD_HEADER", "Column " + CellReference.convertNumToColString(c) + " of the source range has no header", "Every source column needs a name in the header row.");
            if (!heads.add(Values.text(h).trim().toLowerCase(Locale.ROOT)))
                throw new ActionException("EXCEL.BAD_HEADER", "Two source columns are both called '" + Values.text(h) + "'", "Give every source column its own name.");
        }
        if (values == null || values.isEmpty()) throw new ActionException("EXCEL.NO_VALUES", "No value fields given", "Name at least one field to summarise, e.g. [\"Amount\"].");
        String dn = destinationSheet == null || destinationSheet.isBlank() ? uniqueSheetName(wb, "Pivot") : destinationSheet;
        XSSFSheet dst = wb.getSheet(dn) != null ? wb.getSheet(dn) : wb.createSheet(dn);
        CellReference at = new CellReference((destination == null || destination.isBlank() ? "A3" : destination).toUpperCase(Locale.ROOT));
        if (dst == src && at.getRow() >= hr && at.getRow() <= a.getLastCell().getRow() && at.getCol() >= c0 && at.getCol() <= c1)
            throw new ActionException("EXCEL.BAD_RANGE", "The pivot table would start inside its own source range", "Put it on another sheet or outside the source range.");
        if (name != null && !name.isBlank())
            for (XSSFPivotTable p : wb.getPivotTables())
                if (name.equalsIgnoreCase(p.getCTPivotTableDefinition().getName()))
                    throw new ActionException("EXCEL.EXISTS", "A pivot table called '" + name + "' already exists", "Choose another name.");
        // check every field before anything is added to the workbook
        List<Integer> rowIdx = new ArrayList<>(), colIdx = new ArrayList<>(), filterIdx = new ArrayList<>();
        for (Object f : listOf(rows)) rowIdx.add(fieldColumn(f, header, ev, c0, c1, "Row field"));
        for (Object f : listOf(columns)) colIdx.add(fieldColumn(f, header, ev, c0, c1, "Column field"));
        for (Object f : listOf(filters)) filterIdx.add(fieldColumn(f, header, ev, c0, c1, "Filter field"));
        List<Object[]> valueIdx = new ArrayList<>();
        for (Object v : values) {
            String t = Values.text(v).trim();
            int colon = t.lastIndexOf(':');
            String field = colon > 0 ? t.substring(0, colon).trim() : t, fn = colon > 0 ? t.substring(colon + 1).trim().toLowerCase(Locale.ROOT) : "sum";
            DataConsolidateFunction f = switch (fn) {
                case "sum" -> DataConsolidateFunction.SUM;
                case "count" -> DataConsolidateFunction.COUNT;
                case "average", "avg" -> DataConsolidateFunction.AVERAGE;
                case "max" -> DataConsolidateFunction.MAX;
                case "min" -> DataConsolidateFunction.MIN;
                default -> throw new ActionException("EXCEL.BAD_FUNCTION", "'" + fn + "' is not a summary function", "Use sum, count, average, max or min, e.g. Amount:average.");
            };
            int k = fieldColumn(field, header, ev, c0, c1, "Value field");
            String label = switch (f) { case SUM -> "Sum"; case COUNT -> "Count"; case AVERAGE -> "Average"; case MAX -> "Max"; default -> "Min"; }
                    + " of " + Values.text(read(header.getCell(c0 + k), ev)).trim();
            valueIdx.add(new Object[]{f, k, label});
        }
        XSSFPivotTable pt = dst.createPivotTable(new AreaReference(a.getFirstCell(), a.getLastCell(), wb.getSpreadsheetVersion()), at, src);
        for (int k : rowIdx) pt.addRowLabel(k);
        for (int k : colIdx) pt.addColLabel(k);
        for (Object[] v : valueIdx) pt.addColumnLabel((DataConsolidateFunction) v[0], (Integer) v[1], (String) v[2]);
        for (int k : filterIdx) pt.addReportFilter(k);
        String pn = name;
        if (pn == null || pn.isBlank()) {  // the next free PivotTableN, as Excel names them
            Set<String> used = new HashSet<>();
            for (XSSFPivotTable o : wb.getPivotTables()) if (o != pt) used.add(o.getCTPivotTableDefinition().getName().toLowerCase(Locale.ROOT));
            int k = 1;
            while (used.contains("pivottable" + k)) k++;
            pn = "PivotTable" + k;
        }
        pt.getCTPivotTableDefinition().setName(pn);
        pt.getPivotCacheDefinition().getCTPivotCacheDefinition().setRefreshOnLoad(true);
        return out("name", pt.getCTPivotTableDefinition().getName(), "sheet", dst.getSheetName());
    }

    @Action(id = "create_chart", name = "Create chart", category = "Pivot tables and charts",
            description = "Add a column, bar, line or pie chart of a range: the first column gives the categories, the header row the series names and each further column one series.",
            panel = "sheet, range, chart_type, title, destination_sheet, position, width, height | legend, session")
    @Output(name = "range", type = OoaType.STRING, description = "Cells the chart covers, e.g. H2:O17.")
    public Map<String, Object> createChart(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, pattern = RANGE, example = "A1:C13", description = "Data with a header row: categories in the first column, one series per further column.") String range,
            @Input(name = "chart_type", type = OoaType.STRING, required = false, defaultValue = "\"column\"", enumValues = {"column", "bar", "line", "pie"},
                    description = "column (vertical bars), bar (horizontal bars), line, or pie (the first series only).") String chartType,
            @Input(name = "title", type = OoaType.STRING, required = false, example = "Sales by month", description = "Chart title; none when empty.") String title,
            @Input(name = "position", type = OoaType.STRING, required = false, pattern = CELL, description = "Top-left cell of the chart; two columns right of the data when empty.") String position,
            @Input(name = "width", type = OoaType.NUMBER, required = false, defaultValue = "8", min = 1, max = 100, description = "Width in columns.") int width,
            @Input(name = "height", type = OoaType.NUMBER, required = false, defaultValue = "15", min = 1, max = 500, description = "Height in rows.") int height,
            @Input(name = "legend", type = OoaType.STRING, required = false, defaultValue = "\"right\"", enumValues = {"right", "bottom", "top", "left", "none"}, description = "Where the legend goes.") String legend,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet with the data; active sheet when empty.") String sheet,
            @Input(name = "destination_sheet", type = OoaType.STRING, required = false, description = "Sheet to put the chart on; the data sheet when empty; created when it does not exist.") String destinationSheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        XSSFWorkbook wb = xlsx(s, "Charts");
        XSSFSheet src = (XSSFSheet) sheet(s, sheet);
        XSSFSheet dst = destinationSheet == null || destinationSheet.isBlank() ? src
                : wb.getSheet(destinationSheet) != null ? wb.getSheet(destinationSheet) : wb.createSheet(destinationSheet);
        AreaReference a = area(s, range);
        int r0 = a.getFirstCell().getRow(), r1 = a.getLastCell().getRow(), c0 = a.getFirstCell().getCol(), c1 = a.getLastCell().getCol();
        if (r1 <= r0 || c1 <= c0) throw new ActionException("EXCEL.BAD_RANGE", "A chart needs a header row, a category column and at least one value column",
                "Give a range such as A1:C13: names in the first row, categories in the first column.");
        String type = chartType == null || chartType.isBlank() ? "column" : chartType.toLowerCase(Locale.ROOT);
        if (width < 1 || height < 1) throw new ActionException("EXCEL.BAD_SIZE", "Width and height must be at least 1", "Give the size in columns and rows.");
        CellReference p = position == null || position.isBlank() ? new CellReference(r0, c1 + 2) : new CellReference(position.toUpperCase(Locale.ROOT));
        XSSFDrawing drawing = dst.createDrawingPatriarch();
        XSSFClientAnchor anchor = drawing.createAnchor(0, 0, 0, 0, p.getCol(), p.getRow(), p.getCol() + width, p.getRow() + height);
        XSSFChart chart = drawing.createChart(anchor);
        if (title != null && !title.isBlank()) { chart.setTitleText(title); chart.setTitleOverlay(false); }
        String lg = legend == null || legend.isBlank() ? "right" : legend.toLowerCase(Locale.ROOT);
        if (!lg.equals("none")) chart.getOrAddLegend().setPosition(switch (lg) {
            case "bottom" -> org.apache.poi.xddf.usermodel.chart.LegendPosition.BOTTOM;
            case "top" -> org.apache.poi.xddf.usermodel.chart.LegendPosition.TOP;
            case "left" -> org.apache.poi.xddf.usermodel.chart.LegendPosition.LEFT;
            default -> org.apache.poi.xddf.usermodel.chart.LegendPosition.RIGHT;
        });
        var cats = org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory.fromStringCellRange(src,
                new org.apache.poi.ss.util.CellRangeAddress(r0 + 1, r1, c0, c0));
        org.apache.poi.xddf.usermodel.chart.XDDFChartData data;
        if (type.equals("pie")) {
            data = chart.createData(org.apache.poi.xddf.usermodel.chart.ChartTypes.PIE, null, null);
            data.setVaryColors(true);
        } else {
            var bottom = chart.createCategoryAxis(org.apache.poi.xddf.usermodel.chart.AxisPosition.BOTTOM);
            var left = chart.createValueAxis(org.apache.poi.xddf.usermodel.chart.AxisPosition.LEFT);
            left.setCrosses(org.apache.poi.xddf.usermodel.chart.AxisCrosses.AUTO_ZERO);
            data = chart.createData(type.equals("line") ? org.apache.poi.xddf.usermodel.chart.ChartTypes.LINE : org.apache.poi.xddf.usermodel.chart.ChartTypes.BAR, bottom, left);
            if (data instanceof org.apache.poi.xddf.usermodel.chart.XDDFBarChartData bar) {
                bar.setBarDirection(type.equals("bar") ? org.apache.poi.xddf.usermodel.chart.BarDirection.BAR : org.apache.poi.xddf.usermodel.chart.BarDirection.COL);
                left.setCrossBetween(org.apache.poi.xddf.usermodel.chart.AxisCrossBetween.BETWEEN);
            }
            data.setVaryColors(false);
        }
        for (int c = c0 + 1; c <= (type.equals("pie") ? c0 + 1 : c1); c++) {
            var vals = org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory.fromNumericCellRange(src,
                    new org.apache.poi.ss.util.CellRangeAddress(r0 + 1, r1, c, c));
            var series = data.addSeries(cats, vals);
            Row h = src.getRow(r0);
            series.setTitle(h == null || h.getCell(c) == null ? "Series " + (c - c0) : Values.text(read(h.getCell(c), evaluator(s))),
                    new CellReference(src.getSheetName(), r0, c, true, true));
            if (series instanceof org.apache.poi.xddf.usermodel.chart.XDDFLineChartData.Series ls) ls.setSmooth(false);
        }
        chart.plot(data);
        return out("range", addr(p.getRow(), p.getCol()) + ":" + addr(p.getRow() + height - 1, p.getCol() + width - 1));
    }

    @Action(id = "create_table", name = "Create Excel table", category = "Pivot tables and charts",
            description = "Turn a range with a header row into a named Excel table with a table style, like Ctrl+T in Excel.",
            panel = "sheet, range, name, style, banded_rows | session")
    @Output(name = "name", type = OoaType.STRING, description = "Name of the new table.")
    public Map<String, Object> createTable(ActionContext ctx,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, example = "A1:F200", description = "Range including its header row; the used area when empty.") String range,
            @Input(name = "name", type = OoaType.STRING, required = false, example = "Invoices", description = "Table name: letters, digits, _ and ., starting with a letter; Table1, Table2 … when empty.") String name,
            @Input(name = "style", type = OoaType.STRING, required = false, defaultValue = "\"TableStyleMedium2\"", example = "TableStyleLight9",
                    description = "Excel table style: TableStyleLight1–21, TableStyleMedium1–28 or TableStyleDark1–11.") String style,
            @Input(name = "banded_rows", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Shade every other row.") boolean bandedRows,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        XSSFWorkbook wb = xlsx(s, "Excel tables");
        XSSFSheet sh = (XSSFSheet) sheet(s, sheet);
        String rg = range;
        if (rg == null || rg.isBlank()) rg = (String) getTableRange(ctx, sh.getSheetName(), session).get("range");
        if (rg == null || rg.isEmpty()) throw new ActionException("EXCEL.EMPTY", "The sheet has no data", "Write the data first or give a range.");
        AreaReference a = area(s, rg);
        int r0 = a.getFirstCell().getRow(), r1 = a.getLastCell().getRow(), c0 = a.getFirstCell().getCol(), c1 = a.getLastCell().getCol();
        String st = style == null || style.isBlank() ? "TableStyleMedium2" : style.trim();
        if (!st.matches("TableStyle(Light([1-9]|1[0-9]|2[01])|Medium([1-9]|1[0-9]|2[0-8])|Dark([1-9]|1[01]))"))
            throw new ActionException("EXCEL.BAD_STYLE", "'" + style + "' is not an Excel table style", "Use TableStyleLight1–21, TableStyleMedium1–28 or TableStyleDark1–11.");
        for (XSSFTable t : sh.getTables()) {
            AreaReference o = t.getArea();
            if (o.getFirstCell().getRow() <= r1 && o.getLastCell().getRow() >= r0 && o.getFirstCell().getCol() <= c1 && o.getLastCell().getCol() >= c0)
                throw new ActionException("EXCEL.OVERLAP", "The range overlaps the table " + t.getName(), "Pick a range outside existing tables.");
        }
        if (name != null && !name.isBlank()) {
            if (!name.matches("[A-Za-z_\\\\][A-Za-z0-9_.]{0,254}") || name.matches("(?i)[A-Z]{1,3}[0-9]+|R[0-9]*C[0-9]*|[RC]"))
                throw new ActionException("EXCEL.BAD_NAME", "'" + name + "' cannot be a table name", "Start with a letter; use letters, digits, _ and .; it must not look like a cell address.");
            if (wb.getTable(name) != null) throw new ActionException("EXCEL.EXISTS", "A table called '" + name + "' already exists", "Choose another name.");
        }
        // Excel needs one unique text heading per column
        FormulaEvaluator ev = evaluator(s);
        Row h = row(sh, r0);
        Set<String> seen = new HashSet<>();
        for (int c = c0; c <= c1; c++) {
            Cell x = h.getCell(c, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
            Object v = read(x, ev);
            String t = v == null || Values.text(v).isBlank() ? "Column" + (c - c0 + 1) : Values.text(v).trim();
            String u = t;
            for (int i = 2; !seen.add(u.toLowerCase(Locale.ROOT)); i++) u = t + i;
            if (x.getCellType() != CellType.STRING || !u.equals(x.getStringCellValue())) x.setCellValue(u);
        }
        XSSFTable t = sh.createTable(new AreaReference(a.getFirstCell(), a.getLastCell(), wb.getSpreadsheetVersion()));
        if (name != null && !name.isBlank()) { t.setName(name); t.setDisplayName(name); }
        var info = t.getCTTable().isSetTableStyleInfo() ? t.getCTTable().getTableStyleInfo() : t.getCTTable().addNewTableStyleInfo();
        info.setName(st);
        info.setShowRowStripes(bandedRows);
        info.setShowColumnStripes(false);
        info.setShowFirstColumn(false);
        info.setShowLastColumn(false);
        if (r1 == r0) t.getCTTable().setInsertRow(true);
        return out("name", t.getName());
    }

    @Action(id = "text_to_columns", name = "Text to columns", category = "Cells",
            description = "Split the text of a column into several columns at a delimiter, like Excel's Text to Columns; the parts overwrite the cells to the right.",
            panel = "column, delimiter, (Rows: Every used row = / From a row = start_row, end_row), destination, trim, convert_numbers | sheet, session")
    @Output(name = "rows", type = OoaType.NUMBER, description = "Number of cells split.")
    @Output(name = "columns", type = OoaType.NUMBER, description = "Most parts any cell was split into.")
    public Map<String, Object> textToColumns(ActionContext ctx,
            @Input(name = "column", example = "A", description = "Column holding the text: letter or 1-based number.") Object column,
            @Input(name = "delimiter", type = OoaType.STRING, required = false, defaultValue = "\",\"", example = ";",
                    description = "Text between the parts: a character such as , ; | or the words tab or space. Parts inside double quotes are kept whole.") String delimiter,
            @Input(name = "start_row", type = OoaType.NUMBER, required = false, min = 1, description = "First row to split; the first used row when empty.") Integer startRow,
            @Input(name = "end_row", type = OoaType.NUMBER, required = false, min = 1, description = "Last row to split; the last used row when empty.") Integer endRow,
            @Input(name = "destination", required = false, example = "B", description = "Column to write the first part to; the column itself when empty.") Object destination,
            @Input(name = "trim", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Remove spaces around each part.") boolean trim,
            @Input(name = "convert_numbers", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Store parts that are plain numbers, such as 12.5, as numbers, as Excel does.") boolean convertNumbers,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        int col = columnIndex(column);
        int to = destination == null || Values.text(destination).isBlank() ? col : columnIndex(destination);
        String d = delimiter == null || delimiter.isEmpty() ? "," : delimiter.equalsIgnoreCase("tab") ? "\t" : delimiter.equalsIgnoreCase("space") ? " " : delimiter;
        if (startRow != null && endRow != null && endRow < startRow)
            throw new ActionException("EXCEL.BAD_RANGE", "End row " + endRow + " is before start row " + startRow, "Give an end row at or after the start row.");
        int first = startRow != null ? startRow - 1 : Math.max(0, sh.getFirstRowNum()), last = endRow != null ? endRow - 1 : sh.getLastRowNum();
        FormulaEvaluator ev = evaluator(s);
        int rowsSplit = 0, most = 0;
        for (int r = first; r <= last; r++) {
            Row row = sh.getRow(r);
            if (row == null) continue;
            Object v = read(row.getCell(col), ev);
            if (v == null) continue;
            List<String> parts = splitQuoted(Values.text(v), d);
            for (int i = 0; i < parts.size(); i++) {
                String p = trim ? parts.get(i).trim() : parts.get(i);
                Cell c = row.getCell(to + i, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
                if (p.isEmpty()) c.setBlank();
                else if (convertNumbers && p.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?") && !(p.length() > 1 && p.startsWith("0") && !p.startsWith("0.")))
                    c.setCellValue(Double.parseDouble(p));  // 0123 stays text, as a code or account number
                else c.setCellValue(p);
            }
            rowsSplit++;
            most = Math.max(most, parts.size());
        }
        return out("rows", n(rowsSplit), "columns", n(most));
    }

    /** Splits at the delimiter; a part in double quotes keeps its delimiters, and "" inside quotes is one quote. */
    private static List<String> splitQuoted(String text, String d) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"') {
                if (quoted && i + 1 < text.length() && text.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else quoted = !quoted;
            } else if (!quoted && text.startsWith(d, i)) { out.add(cur.toString()); cur.setLength(0); i += d.length() - 1; }
            else cur.append(ch);
        }
        out.add(cur.toString());
        return out;
    }

    // ------------------------------------------------------------------------------------------------
    // Protection
    // ------------------------------------------------------------------------------------------------

    public Map<String, Object> protectWorkbook(ActionContext ctx, String password, String session) { return protectWorkbook(ctx, password, session, true, false); }

    public Map<String, Object> protectWorkbook(ActionContext ctx, Object password, String session, boolean lockStructure, boolean lockWindows) {
        return protectWorkbook(ctx, password, session, lockStructure, lockWindows, null);
    }

    @Action(id = "protect_workbook", name = "Protect workbook", category = "Protection",
            description = "Require a password to open the file, lock the workbook structure and window layout with a password, or both.",
            panel = "[Require a password to open the file: open_password], [Lock the structure with a password: password, lock_structure, lock_windows] | session")
    public Map<String, Object> protectWorkbook(ActionContext ctx,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "Password needed to unlock the structure; a credential from the vault or text.") Object password,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "lock_structure", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Stop sheets being added, removed, moved, renamed or unhidden.") boolean lockStructure,
            @Input(name = "lock_windows", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Also fix the size and position of the workbook windows.") boolean lockWindows,
            @Input(name = "open_password", type = OoaType.CREDENTIAL, required = false,
                    description = "Encrypt the file with this password when it is saved, so it cannot be opened without it.") Object openPassword) {
        WorkbookSession s = session(ctx, session);
        String structure = OfficeCrypto.secret(password), open = OfficeCrypto.secret(openPassword);
        if (structure == null && open == null)
            throw new ActionException("EXCEL.NOTHING_TO_LOCK", "No password was given", "Give a password to open the file, a structure password, or both.");
        if (open != null) {
            if (!(s.wb instanceof XSSFWorkbook)) throw new ActionException("EXCEL.NOT_SUPPORTED", "A password to open needs an .xlsx workbook", "Save the workbook as .xlsx first.");
            s.password = open;
        }
        if (structure != null) {
            XSSFWorkbook wb = xlsx(s, "Workbook protection");
            if (!lockStructure && !lockWindows) throw new ActionException("EXCEL.NOTHING_TO_LOCK", "Neither the structure nor the windows were chosen", "Set lock_structure or lock_windows to true.");
            if (lockStructure) wb.lockStructure(); else wb.unLockStructure();
            if (lockWindows) wb.lockWindows(); else wb.unLockWindows();
            wb.setWorkbookPassword(structure, HashAlgorithm.sha512);
        }
        return Map.of();
    }

    public Map<String, Object> unprotectWorkbook(ActionContext ctx, Object password, String session) { return unprotectWorkbook(ctx, password, session, false); }

    @Action(id = "unprotect_workbook", name = "Unprotect workbook", category = "Protection",
            description = "Stop asking for a password to open the file, unlock a protected workbook structure and windows (the password must match), or both.",
            panel = "remove_open_password, [Unlock the structure: password] | session")
    public Map<String, Object> unprotectWorkbook(ActionContext ctx,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "Structure password; a credential from the vault or text.") Object password,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "remove_open_password", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Save the file without encryption from now on, so it opens without a password.") boolean removeOpenPassword) {
        WorkbookSession s = session(ctx, session);
        String pw = OfficeCrypto.secret(password);
        if (pw == null && !removeOpenPassword)
            throw new ActionException("EXCEL.NOTHING_TO_UNLOCK", "Nothing to unprotect was chosen", "Give the structure password, set remove_open_password, or both.");
        if (removeOpenPassword) s.password = null;
        if (pw != null && s.wb instanceof XSSFWorkbook wb) {
            if ((wb.isStructureLocked() || wb.isWindowsLocked()) && !wb.validateWorkbookPassword(pw))
                throw new ActionException("EXCEL.WRONG_PASSWORD", "The workbook password is wrong", "Check the password stored in the credential vault.");
            wb.unLockStructure();
            wb.unLockWindows();
            wb.setWorkbookPassword(null, null);
        }
        return Map.of();
    }

    public Map<String, Object> protectSheet(ActionContext ctx, String password, String sheet, String session) {
        return protectSheet(ctx, password, sheet, session, true, true, false, false, false, false, false, false, false, false, false);
    }

    public Map<String, Object> protectSheet(ActionContext ctx, Object password, String sheet, String session, boolean selectLocked, boolean selectUnlocked,
                                            boolean formatCells, boolean formatColumns, boolean formatRows, boolean insertRows, boolean insertColumns,
                                            boolean deleteRows, boolean deleteColumns, boolean sort, boolean filter) {
        return protectSheet(ctx, password, sheet, session, selectLocked, selectUnlocked, formatCells, formatColumns, formatRows, insertRows, insertColumns,
                deleteRows, deleteColumns, sort, filter, false, false, false, false);
    }

    @Action(id = "protect_sheet", name = "Protect sheet", category = "Protection",
            description = "Password-protect a worksheet so its locked cells cannot be edited in Excel, choosing which operations people may still perform.",
            panel = "password, allow_format_cells, allow_format_columns, allow_format_rows, allow_insert_columns, allow_insert_rows, allow_insert_hyperlinks, allow_delete_columns, allow_delete_rows, allow_sort, allow_filter, allow_pivot_tables | allow_select_locked, allow_select_unlocked, allow_edit_objects, allow_edit_scenarios, sheet, session")
    public Map<String, Object> protectSheet(ActionContext ctx,
            @Input(name = "password", type = OoaType.CREDENTIAL, description = "Password needed to unprotect the sheet; a credential from the vault or text.") Object password,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "allow_select_locked", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "People may select locked cells.") boolean selectLocked,
            @Input(name = "allow_select_unlocked", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "People may select unlocked cells.") boolean selectUnlocked,
            @Input(name = "allow_format_cells", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may format cells.") boolean formatCells,
            @Input(name = "allow_format_columns", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may change column widths and hide columns.") boolean formatColumns,
            @Input(name = "allow_format_rows", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may change row heights and hide rows.") boolean formatRows,
            @Input(name = "allow_insert_rows", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may insert rows.") boolean insertRows,
            @Input(name = "allow_insert_columns", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may insert columns.") boolean insertColumns,
            @Input(name = "allow_delete_rows", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may delete rows.") boolean deleteRows,
            @Input(name = "allow_delete_columns", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may delete columns.") boolean deleteColumns,
            @Input(name = "allow_sort", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may sort.") boolean sort,
            @Input(name = "allow_filter", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may use AutoFilter.") boolean filter,
            @Input(name = "allow_insert_hyperlinks", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may insert links.") boolean hyperlinks,
            @Input(name = "allow_pivot_tables", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may use and change pivot tables.") boolean pivots,
            @Input(name = "allow_edit_objects", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may change pictures, charts and other objects.") boolean objects,
            @Input(name = "allow_edit_scenarios", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "People may change what-if scenarios.") boolean scenarios) {
        Sheet sh = sheet(session(ctx, session), sheet);
        String pw = OfficeCrypto.secret(password);
        if (pw == null) throw new ActionException("EXCEL.PASSWORD_REQUIRED", "An empty password would leave the sheet unprotected", "Give a password, ideally a credential from the vault.");
        sh.protectSheet(pw);
        if (sh instanceof XSSFSheet x) {  // in the file format a "locked" flag of true means the operation is blocked
            x.lockSelectLockedCells(!selectLocked);
            x.lockSelectUnlockedCells(!selectUnlocked);
            x.lockFormatCells(!formatCells);
            x.lockFormatColumns(!formatColumns);
            x.lockFormatRows(!formatRows);
            x.lockInsertRows(!insertRows);
            x.lockInsertColumns(!insertColumns);
            x.lockDeleteRows(!deleteRows);
            x.lockDeleteColumns(!deleteColumns);
            x.lockSort(!sort);
            x.lockAutoFilter(!filter);
            x.lockInsertHyperlinks(!hyperlinks);
            x.lockPivotTables(!pivots);
            x.lockObjects(!objects);
            x.lockScenarios(!scenarios);
        }
        return Map.of();
    }

    @Action(id = "unprotect_sheet", name = "Unprotect sheet", category = "Protection", description = "Remove protection from a worksheet; for .xlsx files the password is checked first.",
            panel = "password | sheet, session")
    @Output(name = "was_protected", type = OoaType.BOOLEAN, description = "False when the sheet was not protected (nothing to do).")
    public Map<String, Object> unprotectSheet(ActionContext ctx,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "Sheet password; a credential from the vault or text.") Object password,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        Sheet sh = sheet(session(ctx, session), sheet);
        // an unprotected sheet used to crash with IndexOutOfBoundsException inside POI: there is simply nothing to do
        if (!sh.getProtect()) { ctx.info("Sheet '" + sh.getSheetName() + "' is not protected; nothing to unprotect"); return Map.of("was_protected", false); }
        if (sh instanceof XSSFSheet x && x.isSheetLocked() && !x.validateSheetPassword(Objects.requireNonNullElse(OfficeCrypto.secret(password), "")))
            throw new ActionException("EXCEL.WRONG_PASSWORD", "The sheet password is wrong", "Check the password stored in the credential vault.");
        sh.protectSheet(null);
        return Map.of("was_protected", true);
    }

    // ------------------------------------------------------------------------------------------------
    // Edit content
    // ------------------------------------------------------------------------------------------------

    public Map<String, Object> replace(ActionContext ctx, String find, String with, String range, boolean matchCase, boolean wholeCell, String sheet, String session) {
        return replace(ctx, find, with, range, matchCase, wholeCell, sheet, session, "values", "rows", false, "top", null);
    }

    @Action(id = "replace", name = "Replace", category = "Cells",
            description = "Replace text in the cells of a sheet or range, optionally matching case or the whole cell, inside formulas, or only in the first matching cell.",
            panel = "range, find, search_by, match_case, whole_cell, replace_with | first_only, start_from, start_cell, look_in, sheet, session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of cells changed.")
    @Output(name = "cells", type = OoaType.LIST, description = "Addresses of the changed cells, in search order.")
    public Map<String, Object> replace(ActionContext ctx,
            @Input(name = "find", type = OoaType.STRING, description = "Text to look for.") String find,
            @Input(name = "replace_with", type = OoaType.STRING, required = false, defaultValue = "\"\"", description = "Replacement text.") String with,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, description = "Limit to this range; whole sheet when empty.") String range,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Match upper/lower case exactly.") boolean matchCase,
            @Input(name = "whole_cell", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Only replace when the whole cell equals the text.") boolean wholeCell,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "look_in", type = OoaType.STRING, required = false, defaultValue = "\"values\"", enumValues = {"values", "formulas"},
                    description = "values changes text cells; formulas also changes the formula text of formula cells, e.g. a sheet name inside references.") String lookIn,
            @Input(name = "search_by", type = OoaType.STRING, required = false, defaultValue = "\"rows\"", enumValues = {"rows", "columns"},
                    description = "Search order: rows goes across each row first, columns goes down each column first; matters with first_only.") String searchBy,
            @Input(name = "first_only", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Change only the first matching cell in search order.") boolean firstOnly,
            @Input(name = "start_from", type = OoaType.STRING, required = false, defaultValue = "\"top\"", enumValues = {"top", "active_cell", "cell", "end"},
                    description = "Where the search starts: the top of the sheet, the active cell, a given cell (start_cell), or the end (searching backwards); it goes round to the start, as Excel does.") String startFrom,
            @Input(name = "start_cell", type = OoaType.STRING, required = false, visibleWhen = "start_from=cell", example = "C10", description = "The cell the search starts at.") String startCell) {
        if (find == null || find.isEmpty()) throw new ActionException("EXCEL.EMPTY_FIND", "Text to find is empty", "Give the text to replace.");
        WorkbookSession s = session(ctx, session);
        Sheet sh = sheet(s, sheet);
        String rep = with == null ? "" : with;
        AreaReference a = range == null || range.isBlank() ? null : area(s, range);
        boolean formulas = "formulas".equalsIgnoreCase(lookIn);
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(find), matchCase ? 0 : java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
        List<Cell> cells = new ArrayList<>();
        for (Row r : sh) for (Cell c : r) {
            if (c.getCellType() != CellType.STRING && !(formulas && c.getCellType() == CellType.FORMULA)) continue;
            if (a != null && !a.isWholeColumnReference() && !inArea(a, c)) continue;
            cells.add(c);
        }
        if ("columns".equalsIgnoreCase(searchBy)) cells.sort(Comparator.comparingInt(Cell::getColumnIndex).thenComparingInt(Cell::getRowIndex));
        cells = fromStart(cells, sh, startFrom, startCell, "columns".equalsIgnoreCase(searchBy));
        List<Object> changed = new ArrayList<>();
        for (Cell c : cells) {
            boolean f = c.getCellType() == CellType.FORMULA;
            String v = f ? c.getCellFormula() : c.getStringCellValue();
            String nv;
            if (wholeCell) nv = (matchCase ? v.equals(find) : v.equalsIgnoreCase(find)) ? rep : v;
            else nv = p.matcher(v).replaceAll(java.util.regex.Matcher.quoteReplacement(rep));
            if (nv.equals(v)) continue;
            if (f) {
                try { c.setCellFormula(nv); }
                catch (RuntimeException e) { throw new ActionException("EXCEL.BAD_FORMULA", "Replacing in " + addr(c.getRowIndex(), c.getColumnIndex()) + " gives an invalid formula '" + nv + "'", "Check the replacement text."); }
            } else c.setCellValue(nv);
            changed.add(addr(c.getRowIndex(), c.getColumnIndex()));
            if (firstOnly) break;
        }
        return out("count", n(changed.size()), "cells", changed);
    }

    /**
     * The cells in search order from where the search starts (G3, as Excel's Find from the active cell): those at or after
     * the start first, then round from the top; "end" searches backwards from the last cell.
     */
    static List<Cell> fromStart(List<Cell> inOrder, Sheet sh, String startFrom, String startCell, boolean byColumns) {
        String from = startFrom == null || startFrom.isBlank() ? "top" : startFrom.strip();
        if (from.equals("top")) return inOrder;
        if (from.equals("end")) { List<Cell> r = new ArrayList<>(inOrder); Collections.reverse(r); return r; }
        String at = from.equals("active_cell") ? activeCell(sh) : startCell;
        if (!from.equals("active_cell") && !from.equals("cell"))
            throw new ActionException("EXCEL.BAD_OPTION", "Unknown start '" + startFrom + "'", "Use top, active_cell, cell or end.");
        if (at == null || at.isBlank()) throw new ActionException("EXCEL.BAD_CELL", "Give the cell the search starts at", "Fill in start_cell, e.g. C10.");
        CellReference ref = new CellReference(at.strip());
        Comparator<int[]> order = byColumns ? Comparator.<int[]>comparingInt(x -> x[1]).thenComparingInt(x -> x[0]) : Comparator.<int[]>comparingInt(x -> x[0]).thenComparingInt(x -> x[1]);
        int[] start = {ref.getRow(), ref.getCol()};
        List<Cell> after = new ArrayList<>(), before = new ArrayList<>();
        for (Cell c : inOrder) (order.compare(new int[]{c.getRowIndex(), c.getColumnIndex()}, start) >= 0 ? after : before).add(c);
        after.addAll(before);
        return after;
    }

    public Map<String, Object> find(ActionContext ctx, String text, boolean matchCase, String sheet, String session, String range, boolean wholeCell, String lookIn, String searchBy) {
        return find(ctx, text, matchCase, sheet, session, range, wholeCell, lookIn, searchBy, "top", null);
    }

    public Map<String, Object> replace(ActionContext ctx, String find, String with, String range, boolean matchCase, boolean wholeCell, String sheet, String session,
            String lookIn, String searchBy, boolean firstOnly) {
        return replace(ctx, find, with, range, matchCase, wholeCell, sheet, session, lookIn, searchBy, firstOnly, "top", null);
    }

    private static boolean inArea(AreaReference a, Cell c) {
        return c.getRowIndex() >= a.getFirstCell().getRow() && c.getRowIndex() <= a.getLastCell().getRow()
                && c.getColumnIndex() >= a.getFirstCell().getCol() && c.getColumnIndex() <= a.getLastCell().getCol();
    }

    private record Snap(CellType type, Object value, CellStyle style) { }

    private static Snap snap(Cell c) {
        if (c == null) return null;
        Object v = switch (c.getCellType()) {
            case STRING -> c.getStringCellValue();
            case NUMERIC -> c.getNumericCellValue();
            case BOOLEAN -> c.getBooleanCellValue();
            case FORMULA -> c.getCellFormula();
            case ERROR -> c.getErrorCellValue();
            default -> null;
        };
        return new Snap(c.getCellType(), v, c.getCellStyle());
    }

    private static void restore(Snap x, Row row, int col) {
        Cell old = row.getCell(col);
        if (x == null) { if (old != null) row.removeCell(old); return; }
        Cell c = old == null ? row.createCell(col) : old;
        c.setCellStyle(x.style());
        switch (x.type()) {
            case STRING -> c.setCellValue((String) x.value());
            case NUMERIC -> c.setCellValue((Double) x.value());
            case BOOLEAN -> c.setCellValue((Boolean) x.value());
            case FORMULA -> c.setCellFormula((String) x.value());
            case ERROR -> c.setCellErrorValue((Byte) x.value());
            default -> c.setBlank();
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compareValues(Object a, Object b) {
        int ra = rank(a), rb = rank(b);
        if (ra != rb) return Integer.compare(ra, rb);
        if (a instanceof String x && b instanceof String y) return x.compareToIgnoreCase(y);
        if (a instanceof Comparable x && a.getClass() == b.getClass()) return x.compareTo(b);
        return Values.text(a).compareToIgnoreCase(Values.text(b));
    }

    private static int rank(Object v) {
        if (v instanceof BigDecimal || v instanceof LocalDateTime) return 0;
        if (v instanceof String) return 1;
        if (v instanceof Boolean) return 2;
        return 3;
    }

    /** Resolve a column given as letters, a 1-based number, or (with a header row) a header name. */
    private static int resolveColumn(Object column, Row header, FormulaEvaluator ev) {
        String t = Values.text(column).trim();
        if (header != null) for (Cell c : header) {
            Object v = read(c, ev);
            if (v != null && Values.text(v).trim().equalsIgnoreCase(t)) return c.getColumnIndex();
        }
        return columnIndex(column);
    }

    public Map<String, Object> sortRange(ActionContext ctx, Object column, boolean descending, boolean header, String range, String sheet, String session) {
        return sortRange(ctx, column, descending, (Boolean) header, range, sheet, session, null, false);
    }

    public Map<String, Object> sortRange(ActionContext ctx, Object column, boolean descending, Boolean header, String range, String sheet, String session, Object thenBy, boolean thenDescending) {
        return sortRange(ctx, column, descending, header, range, sheet, session, thenBy, thenDescending, null, false, "auto");
    }

    /** Sort keys compared as numbers or as text when the step says so; as they are otherwise. */
    private static Object sortKey(Object v, String as) {
        if (v == null) return null;
        return switch (as) {
            case "number" -> { BigDecimal d = asNumber(v instanceof String t ? t.replace(",", "").trim() : v); yield d == null ? Values.text(v) : d; }
            case "text" -> Values.text(v);
            default -> v;
        };
    }

    @Action(id = "sort_range", name = "Sort", category = "Cells",
            description = "Sort the rows of a range, an Excel table or the used area by one column and an optional second column, ascending or descending, keeping a header row in place; or sort only that column's cells.",
            panel = "sheet, (Sort: The used area = / A range = range / An Excel table = table), header, column, descending, sort_as | then_by, then_descending, only_column, session")
    public Map<String, Object> sortRange(ActionContext ctx,
            @Input(name = "column", example = "C", description = "Sort column: letter, 1-based sheet column number, or header name.") Object column,
            @Input(name = "descending", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Sort from largest to smallest.") boolean descending,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, description = "The first row is a header and stays at the top; the workbook's open setting (true by default) when empty.") Boolean header,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = RANGE, description = "Range to sort; the used area when empty.") String range,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "then_by", required = false, example = "A", description = "Second sort column used when the first column's values are equal: letter, number or header name.") Object thenBy,
            @Input(name = "then_descending", type = OoaType.BOOLEAN, required = false, defaultValue = "false", visibleWhen = "then_by!=", description = "Sort the second column from largest to smallest.") boolean thenDescending,
            @Input(name = "table", type = OoaType.STRING, required = false, description = "Excel table name, e.g. Table1: sort that table's rows (its header row stays); sheet and range are then not used.") String tableName,
            @Input(name = "only_column", type = OoaType.BOOLEAN, required = false, defaultValue = "false", tone = "danger",
                    description = "Sort only the cells of the sort column and leave the other columns as they are (rows no longer stay together).") boolean onlyColumn,
            @Input(name = "sort_as", type = OoaType.STRING, required = false, defaultValue = "\"auto\"", enumValues = {"auto", "number", "text"},
                    description = "auto keeps numbers before text as Excel does; number sorts numbers written as text by their value; text sorts everything as text.") String sortAs) {
        WorkbookSession s = session(ctx, session);
        if (tableName != null && !tableName.isBlank()) {
            XSSFTable xt = table(xlsx(s, "Excel tables"), tableName);
            CellReference a = xt.getStartCellReference(), b = xt.getEndCellReference();
            sheet = xt.getSheetName();
            header = xt.getHeaderRowCount() > 0;
            range = addr(a.getRow(), a.getCol()) + ":" + addr(b.getRow(), b.getCol());
        }
        String as = sortAs == null || sortAs.isBlank() ? "auto" : sortAs.trim().toLowerCase(Locale.ROOT);
        if (!List.of("auto", "number", "text").contains(as)) throw new ActionException("EXCEL.BAD_OPTION", "sort_as must be auto, number or text, not '" + sortAs + "'", "Pick auto, number or text.");
        Sheet sh = sheet(s, sheet);
        boolean hdr = header == null ? s.header : header;
        String rg = range;
        if (rg == null || rg.isBlank()) {
            rg = (String) getTableRange(ctx, sh.getSheetName(), session).get("range");
            if (rg.isEmpty()) return Map.of();
        }
        AreaReference a = area(s, rg);
        FormulaEvaluator ev = evaluator(s);
        int r0 = a.getFirstCell().getRow() + (hdr ? 1 : 0), r1 = a.getLastCell().getRow();
        int c0 = a.getFirstCell().getCol(), c1 = a.getLastCell().getCol();
        Row headRow = hdr ? sh.getRow(a.getFirstCell().getRow()) : null;
        int key = resolveColumn(column, headRow, ev);
        if (key < c0 || key > c1) throw new ActionException("EXCEL.BAD_COLUMN", "Sort column is outside the range " + rg, "Pick a column inside the range.");
        boolean second = thenBy != null && !Values.text(thenBy).isBlank();
        int key2 = second ? resolveColumn(thenBy, headRow, ev) : -1;
        if (second && (key2 < c0 || key2 > c1)) throw new ActionException("EXCEL.BAD_COLUMN", "Second sort column is outside the range " + rg, "Pick a column inside the range.");
        if (onlyColumn) { c0 = key; c1 = key; }
        List<Object[]> rows = new ArrayList<>();
        for (int r = r0; r <= r1; r++) {
            Row row = sh.getRow(r);
            Snap[] cells = new Snap[c1 - c0 + 1];
            for (int c = c0; c <= c1; c++) cells[c - c0] = row == null ? null : snap(row.getCell(c));
            rows.add(new Object[]{row == null ? null : sortKey(read(row.getCell(key), ev), as), cells,
                    row == null || !second || onlyColumn ? null : sortKey(read(row.getCell(key2), ev), as), r});
        }
        Comparator<Object[]> cmp = (x, y) -> {
            int v = compareKeys(x[0], y[0], descending);
            return v != 0 || !second ? v : compareKeys(x[2], y[2], thenDescending);
        };
        rows.sort(cmp);
        for (int i = 0; i < rows.size(); i++) {
            Snap[] cells = (Snap[]) rows.get(i)[1];
            int moved = r0 + i - (Integer) rows.get(i)[3];
            Row row = row(sh, r0 + i);
            // a formula moves with its row, as in Excel: =B3*0.2 sorted up to row 2 becomes =B2*0.2 ($ references stay)
            for (int c = c0; c <= c1; c++) restore(movedFormula(s, sh, cells[c - c0], moved), row, c);
        }
        return Map.of();
    }

    /** The snapshot with its formula's relative row references moved by dr rows; unchanged when it holds no formula. */
    private static Snap movedFormula(WorkbookSession s, Sheet sh, Snap x, int dr) {
        if (x == null || x.type() != CellType.FORMULA || dr == 0) return x;
        FormulaParsingWorkbook fpw = s.wb instanceof XSSFWorkbook w ? XSSFEvaluationWorkbook.create(w)
                : org.apache.poi.hssf.usermodel.HSSFEvaluationWorkbook.create((org.apache.poi.hssf.usermodel.HSSFWorkbook) s.wb);
        Ptg[] ptgs;
        try { ptgs = FormulaParser.parse((String) x.value(), fpw, FormulaType.CELL, s.wb.getSheetIndex(sh)); }
        catch (RuntimeException e) { return x; }
        int last = s.wb.getSpreadsheetVersion().getLastRowIndex();
        for (Ptg p : ptgs) {
            if (p instanceof RefPtgBase r && r.isRowRelative()) r.setRow(Math.max(0, Math.min(last, r.getRow() + dr)));
            else if (p instanceof AreaPtgBase a) {
                if (a.isFirstRowRelative()) a.setFirstRow(Math.max(0, Math.min(last, a.getFirstRow() + dr)));
                if (a.isLastRowRelative()) a.setLastRow(Math.max(0, Math.min(last, a.getLastRow() + dr)));
            }
        }
        return new Snap(CellType.FORMULA, FormulaRenderer.toFormulaString((FormulaRenderingWorkbook) fpw, ptgs), x.style());
    }

    /** Compares sort keys; empty keys always sort last. */
    private static int compareKeys(Object x, Object y, boolean descending) {
        if (x == null || y == null) return x == null ? (y == null ? 0 : 1) : -1;
        int v = compareValues(x, y);
        return descending ? -v : v;
    }

    public Map<String, Object> filter(ActionContext ctx, Object column, String operator, Object value, boolean matchCase, boolean header, String sheet, String session) {
        return filter(ctx, column, operator, value, matchCase, (Boolean) header, sheet, session, null, false);
    }

    public Map<String, Object> filter(ActionContext ctx, Object column, String operator, Object value, boolean matchCase, Boolean header,
                                      String sheet, String session, Object valueTo, boolean hideRows) {
        return filter(ctx, column, operator, value, matchCase, header, sheet, session, valueTo, hideRows, null, null);
    }

    public Map<String, Object> filter(ActionContext ctx, Object column, String operator, Object value, boolean matchCase, Boolean header,
                                      String sheet, String session, Object valueTo, boolean hideRows, String tableName, String range) {
        return filter(ctx, column, operator, value, matchCase, header, sheet, session, valueTo, hideRows, tableName, range, false, false);
    }

    /** Shows every row an Excel filter (or an earlier hide_rows) hid inside the area, and removes the sheet's filter. */
    private static int clearFilter(WorkbookSession s, Sheet sh, int r0, int r1, boolean keepButtons) {
        int shown = 0;
        int first = r0, last = r1;
        if (sh instanceof XSSFSheet xs && xs.getCTWorksheet().isSetAutoFilter()) {
            String ref = xs.getCTWorksheet().getAutoFilter().getRef();
            if (ref != null && !ref.isBlank()) {
                org.apache.poi.ss.util.CellRangeAddress a = org.apache.poi.ss.util.CellRangeAddress.valueOf(ref);
                first = a.getFirstRow() + 1; last = a.getLastRow();
            }
            if (keepButtons) {
                dropFilterColumns(xs);
            } else {
                xs.getCTWorksheet().unsetAutoFilter();
                int idx = s.wb.getSheetIndex(sh);
                for (Name n : new ArrayList<>(s.wb.getAllNames()))
                    if ("_xlnm._FilterDatabase".equalsIgnoreCase(n.getNameName()) && n.getSheetIndex() == idx) s.wb.removeName(n);
            }
        }
        if (first < 0) first = sh.getFirstRowNum();
        if (last < 0) last = sh.getLastRowNum();
        for (int r = Math.max(0, first); r <= last; r++) {
            Row row = sh.getRow(r);
            if (row != null && row.getZeroHeight()) { row.setZeroHeight(false); shown++; }
        }
        return shown;
    }

    private static final String SS_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    /**
     * Writes the condition as an Excel filter on one column of the area, so Excel shows the filter buttons and the
     * criteria (the filter elements are written as XML: the trimmed schema POI ships has no classes for them).
     */
    private static void excelFilter(XSSFSheet xs, int top, int bottom, int c0, int c1, int col, String op, Object value, Object valueTo) {
        xs.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(top, bottom, c0, c1));
        String v = value == null ? "" : Values.text(value);
        try (org.apache.xmlbeans.XmlCursor c = xs.getCTWorksheet().getAutoFilter().newCursor()) {
            c.toEndToken();
            c.beginElement("filterColumn", SS_NS);
            c.insertAttributeWithValue("colId", String.valueOf(col));
            switch (op) {
                case "equals" -> { c.beginElement("filters", SS_NS); c.beginElement("filter", SS_NS); c.insertAttributeWithValue("val", v); }
                case "empty" -> { c.beginElement("filters", SS_NS); c.insertAttributeWithValue("blank", "1"); }
                default -> {
                    c.beginElement("customFilters", SS_NS);
                    switch (op) {
                        case "not_equals" -> custom(c, "notEqual", v);
                        case "contains" -> custom(c, "equal", "*" + v + "*");
                        case "not_contains" -> custom(c, "notEqual", "*" + v + "*");
                        case "starts_with" -> custom(c, "equal", v + "*");
                        case "ends_with" -> custom(c, "equal", "*" + v);
                        case "gt" -> custom(c, "greaterThan", v);
                        case "gte" -> custom(c, "greaterThanOrEqual", v);
                        case "lt" -> custom(c, "lessThan", v);
                        case "lte" -> custom(c, "lessThanOrEqual", v);
                        case "between" -> {
                            c.insertAttributeWithValue("and", "1");
                            custom(c, "greaterThanOrEqual", v);
                            custom(c, "lessThanOrEqual", Values.text(valueTo));
                        }
                        case "not_empty" -> custom(c, "notEqual", " ");
                        default -> throw new ActionException("EXCEL.BAD_OPERATOR", "Unknown operator '" + op + "'", "Use equals, not_equals, contains, starts_with, ends_with, gt, gte, lt, lte, between, empty or not_empty.");
                    }
                }
            }
        }
    }

    /** One customFilter element inside the customFilters element the cursor is in; the cursor stays inside customFilters. */
    private static void custom(org.apache.xmlbeans.XmlCursor c, String operator, String val) {
        c.beginElement("customFilter", SS_NS);
        c.insertAttributeWithValue("operator", operator);
        c.insertAttributeWithValue("val", val);
        c.toNextToken();
    }

    /** The filter columns of a sheet's Excel filter, each as "colId kind [operator:]val ...", for checks and tests. */
    static List<String> filterColumns(XSSFSheet xs) {
        List<String> out = new ArrayList<>();
        if (!xs.getCTWorksheet().isSetAutoFilter()) return out;
        try (org.apache.xmlbeans.XmlCursor c = xs.getCTWorksheet().getAutoFilter().newCursor()) {
            if (!c.toFirstChild()) return out;
            do {
                StringBuilder sb = new StringBuilder(String.valueOf(c.getAttributeText(new javax.xml.namespace.QName("colId"))));
                try (org.apache.xmlbeans.XmlCursor k = c.newCursor()) {
                    if (k.toFirstChild()) {
                        sb.append(' ').append(k.getName().getLocalPart());
                        String blank = k.getAttributeText(new javax.xml.namespace.QName("blank"));
                        if (blank != null) sb.append(" blank");
                        if (k.toFirstChild()) do {
                            String opr = k.getAttributeText(new javax.xml.namespace.QName("operator"));
                            sb.append(' ').append(opr == null ? "" : opr + ":").append(k.getAttributeText(new javax.xml.namespace.QName("val")));
                        } while (k.toNextSibling());
                    }
                }
                out.add(sb.toString());
            } while (c.toNextSibling());
        }
        return out;
    }

    /** Removes the filter columns (the conditions) of the sheet's Excel filter, keeping its buttons. */
    private static void dropFilterColumns(XSSFSheet xs) {
        try (org.apache.xmlbeans.XmlCursor c = xs.getCTWorksheet().getAutoFilter().newCursor()) {
            while (c.toFirstChild()) c.removeXml();
        }
    }

    @Action(id = "clear_filter", name = "Clear filter", category = "Cells",
            description = "Show every row a filter hid on a sheet and remove the sheet's Excel filter, or keep its buttons and drop only the conditions.",
            panel = "sheet, keep_filter_buttons | session")
    @Output(name = "rows_shown", type = OoaType.NUMBER, description = "Number of rows that were hidden and are shown again.")
    public Map<String, Object> clearFilter(ActionContext ctx,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "keep_filter_buttons", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Keep the filter buttons on the header row and only remove the conditions.") boolean keepButtons,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        return out("rows_shown", n(clearFilter(s, sheet(s, sheet), -1, -1, keepButtons)));
    }

    @Action(id = "filter", name = "Filter", category = "Cells",
            description = "Return the rows of a sheet, a range or an Excel table whose value in one column matches a condition, as a Data Table; optionally also hide the other rows, or put the condition into the file as a real Excel filter.",
            panel = "sheet, (Filter: The used area = / A range = range / An Excel table = table), header, column, operator, value, value_to, match_case, clear_existing | apply_in_file, hide_rows, session")
    @Output(name = "table", type = OoaType.TABLE, description = "Matching rows with the sheet's column names.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of matching rows.")
    @SuppressWarnings("unchecked")
    public Map<String, Object> filter(ActionContext ctx,
            @Input(name = "column", example = "Status", description = "Column to test: header name, letter or 1-based number.") Object column,
            @Input(name = "operator", type = OoaType.STRING, required = false, defaultValue = "\"equals\"",
                    enumValues = {"equals", "not_equals", "contains", "not_contains", "starts_with", "ends_with", "gt", "gte", "lt", "lte", "between", "empty", "not_empty"},
                    description = "How the cell is compared with the value; between keeps values from value to value_to, both included.") String operator,
            @Input(name = "value", required = false, visibleWhen = "operator!=empty|not_empty", description = "Value to compare with; not needed for empty and not_empty.") Object value,
            @Input(name = "match_case", type = OoaType.BOOLEAN, required = false, defaultValue = "false", visibleWhen = "operator=equals|not_equals|contains|not_contains|starts_with|ends_with", description = "Match upper/lower case exactly for text comparisons.") boolean matchCase,
            @Input(name = "header", type = OoaType.BOOLEAN, required = false, description = D_HEADER) Boolean header,
            @Input(name = "sheet", type = OoaType.STRING, required = false, description = "Sheet name; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "value_to", required = false, visibleWhen = "operator=between", description = "Upper bound for the between operator.") Object valueTo,
            @Input(name = "hide_rows", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Also hide the sheet rows that do not match (and show the ones that do), like an AutoFilter; save to keep it.") boolean hideRows,
            @Input(name = "table", type = OoaType.STRING, required = false,
                    description = "Excel table name, e.g. Table1: filter only the rows of that table (its header row gives the column names); sheet and range are then not used.") String tableName,
            @Input(name = "range", type = OoaType.STRING, required = false, pattern = "^[A-Za-z]{1,3}[1-9][0-9]*:[A-Za-z]{1,3}[1-9][0-9]*$", example = "B3:F40",
                    description = "Filter only this range of the sheet; the whole used area when empty. A column letter or number still means the sheet column.") String range,
            @Input(name = "apply_in_file", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Also put the condition into the workbook as an Excel filter: the header gets filter buttons, the other rows are hidden, and Excel shows the condition; save to keep it.") boolean applyInFile,
            @Input(name = "clear_existing", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "First show the rows an earlier filter hid and remove the sheet's Excel filter.") boolean clearExisting) {
        WorkbookSession s = session(ctx, session);
        boolean hdr = header == null ? s.header : header;
        int c0 = 0, r0 = -1, r1 = -1;   // area filtered: sheet columns from c0, rows r0..r1 (-1: the used area)
        Map<String, Object> all;
        if (tableName != null && !tableName.isBlank()) {
            XSSFTable xt = table(xlsx(s, "Excel tables"), tableName);
            CellReference a = xt.getStartCellReference(), b = xt.getEndCellReference();
            sheet = xt.getSheetName();
            hdr = xt.getHeaderRowCount() > 0;
            range = addr(a.getRow(), a.getCol()) + ":" + addr(b.getRow(), b.getCol());
        }
        if (applyInFile && !hdr) throw new ActionException("EXCEL.BAD_FILTER", "An Excel filter needs a header row for its buttons", "Tick header, or leave apply_in_file off.");
        if (range != null && !range.isBlank()) {
            AreaReference a = area(s, range);
            c0 = a.getFirstCell().getCol(); r0 = a.getFirstCell().getRow(); r1 = a.getLastCell().getRow();
            if (clearExisting) clearFilter(s, sheet(s, sheet), r0, r1, false);
            all = getRange(ctx, addr(r0, c0) + ":" + addr(r1, a.getLastCell().getCol()), hdr, sheet, session, "value");
        } else {
            if (clearExisting) clearFilter(s, sheet(s, sheet), -1, -1, false);
            all = getAllCells(ctx, sheet, hdr, session);
        }
        Map<String, Object> t = (Map<String, Object>) all.get("table");
        List<?> cols = (List<?>) t.get("columns");
        String name = Values.text(column).trim();
        int idx = -1;
        for (int i = 0; i < cols.size(); i++) if (Values.text(cols.get(i)).equalsIgnoreCase(name)) { idx = i; break; }
        if (idx < 0) {
            idx = columnIndex(column) - c0;  // the table starts at sheet column c0 (A for a whole sheet)
            if (idx < 0 || idx >= cols.size()) throw new ActionException("EXCEL.BAD_COLUMN", "Column '" + name + "' not found", "Columns: " + cols + ".");
        }
        String op = operator == null ? "equals" : operator.toLowerCase(Locale.ROOT);
        if (op.equals("between") && (value == null || valueTo == null))
            throw new ActionException("EXCEL.BAD_FILTER", "The between operator needs value and value_to", "Set both bounds.");
        List<Object> hits = new ArrayList<>();
        for (Object r : (List<?>) t.get("rows")) {
            Object v = ((List<?>) r).get(idx);
            if (filterMatch(v, op, value, valueTo, matchCase)) hits.add(r);
        }
        if (hideRows || applyInFile) {
            Sheet sh = sheet(s, sheet);
            FormulaEvaluator ev = evaluator(s);
            int top = r0;
            if (top < 0) { top = sh.getFirstRowNum(); for (Row row : sh) if (!blankRow(row)) { top = row.getRowNum(); break; } }
            int first = top + (hdr ? 1 : 0), last = r1 < 0 ? sh.getLastRowNum() : r1;
            for (int r = first; r >= 0 && r <= last; r++) {
                Row row = sh.getRow(r);
                if (row == null || blankRow(row)) continue;
                row.setZeroHeight(!filterMatch(read(row.getCell(c0 + idx), ev), op, value, valueTo, matchCase));
            }
            if (applyInFile) {
                if (!(sh instanceof XSSFSheet xs)) throw new ActionException("EXCEL.XLSX_ONLY", "An Excel filter in the file needs an .xlsx workbook", "Save the workbook as .xlsx first, or use hide_rows.");
                excelFilter(xs, top, Math.max(top, last), c0, c0 + cols.size() - 1, idx, op, value, valueTo);
            }
        }
        return out("table", Values.table(cols.stream().map(Values::text).toList(), hits), "count", n(hits.size()));
    }

    private static boolean filterMatch(Object cell, String op, Object value, Object valueTo, boolean matchCase) {
        return switch (op) {
            case "between" -> matches(cell, "gte", value, matchCase) && matches(cell, "lte", valueTo, matchCase);
            case "not_contains" -> !matches(cell, "contains", value, matchCase);
            default -> matches(cell, op, value, matchCase);
        };
    }

    private static boolean matches(Object cell, String op, Object value, boolean matchCase) {
        boolean empty = cell == null || Values.text(cell).isBlank();
        if (op.equals("empty")) return empty;
        if (op.equals("not_empty")) return !empty;
        if (op.equals("gt") || op.equals("gte") || op.equals("lt") || op.equals("lte")) {
            if (empty || value == null) return false;
            int c;
            BigDecimal a = asNumber(cell), b = asNumber(value);
            if (a != null && b != null) c = a.compareTo(b);
            else c = Values.text(cell).compareToIgnoreCase(Values.text(value));
            return switch (op) { case "gt" -> c > 0; case "gte" -> c >= 0; case "lt" -> c < 0; default -> c <= 0; };
        }
        String x = cell == null ? "" : Values.text(cell), y = value == null ? "" : Values.text(value);
        BigDecimal a = asNumber(cell), b = asNumber(value);
        boolean eq = a != null && b != null ? a.compareTo(b) == 0 : matchCase ? x.equals(y) : x.equalsIgnoreCase(y);
        if (!matchCase) { x = x.toLowerCase(Locale.ROOT); y = y.toLowerCase(Locale.ROOT); }
        return switch (op) {
            case "equals" -> eq;
            case "not_equals" -> !eq;
            case "contains" -> x.contains(y);
            case "starts_with" -> x.startsWith(y);
            case "ends_with" -> x.endsWith(y);
            default -> throw new ActionException("EXCEL.BAD_OPERATOR", "Unknown operator '" + op + "'", "Use equals, not_equals, contains, starts_with, ends_with, gt, gte, lt, lte, empty or not_empty.");
        };
    }

    private static BigDecimal asNumber(Object v) {
        if (v instanceof BigDecimal d) return d;
        if (v instanceof Number n) return new BigDecimal(n.toString());
        if (v instanceof String s) try { return new BigDecimal(s.trim()); } catch (NumberFormatException e) { return null; }
        return null;
    }

    // ------------------------------------------------------------------------------------------------
    // Excel tables (ListObjects)
    // ------------------------------------------------------------------------------------------------

    private static XSSFTable table(XSSFWorkbook wb, String name) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < wb.getNumberOfSheets(); i++) for (XSSFTable t : wb.getSheetAt(i).getTables()) {
            if (t.getName().equalsIgnoreCase(name) || t.getDisplayName().equalsIgnoreCase(name)) return t;
            names.add(t.getName());
        }
        throw new ActionException("EXCEL.NO_TABLE", "Excel table '" + name + "' not found", names.isEmpty() ? "The workbook has no Excel tables." : "Tables: " + String.join(", ", names) + ".");
    }

    @Action(id = "insert_table_column", name = "Insert table column", category = "Tables",
            description = "Add a named column to an Excel table, moving the table cells to its right over by one.",
            panel = "table, column_name, position | session")
    @Output(name = "column_name", type = OoaType.STRING, description = "Header of the new column.")
    public Map<String, Object> insertTableColumn(ActionContext ctx,
            @Input(name = "table", type = OoaType.STRING, description = "Excel table name, e.g. Table1.") String tableName,
            @Input(name = "column_name", type = OoaType.STRING, required = false, description = "Header for the new column; ColumnN (the next free number) when empty.") String columnName,
            @Input(name = "position", type = OoaType.NUMBER, required = false, min = 1, description = "1-based position inside the table; at the end when empty.") Integer position,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        XSSFWorkbook wb = xlsx(session(ctx, session), "Excel tables");
        XSSFTable t = table(wb, tableName);
        if (columnName == null || columnName.isBlank()) {
            Set<String> taken = new HashSet<>();
            for (XSSFTableColumn col : t.getColumns()) taken.add(col.getName().toLowerCase(Locale.ROOT));
            int k = t.getColumnCount() + 1;
            while (taken.contains("column" + k)) k++;
            columnName = "Column" + k;
        }
        for (XSSFTableColumn col : t.getColumns()) if (col.getName().equalsIgnoreCase(columnName))
            throw new ActionException("EXCEL.COLUMN_EXISTS", "Table '" + tableName + "' already has a column '" + columnName + "'", "Choose another column name.");
        XSSFSheet sh = t.getXSSFSheet();
        CellReference a = t.getStartCellReference(), b = t.getEndCellReference();
        int n = b.getCol() - a.getCol() + 1;
        int pos = position == null ? n : position - 1;
        if (pos < 0 || pos > n) throw new ActionException("EXCEL.BAD_POSITION", "Position must be between 1 and " + (n + 1), "Leave position empty to add at the end.");
        int at = a.getCol() + pos;
        for (int r = a.getRow(); r <= b.getRow(); r++) {
            Row row = row(sh, r);
            for (int c = b.getCol(); c >= at; c--) copyCell(row.getCell(c), row, c + 1);
            copyCell(null, row, at);
        }
        row(sh, a.getRow()).createCell(at).setCellValue(columnName);
        t.createColumn(columnName, pos);
        t.setArea(new AreaReference(a, new CellReference(b.getRow(), b.getCol() + 1), SpreadsheetVersion.EXCEL2007));
        t.updateHeaders();
        return out("column_name", columnName);
    }

    /** Earlier signature, kept for callers written before column_position. */
    public Map<String, Object> deleteTableColumn(ActionContext ctx, String tableName, String columnName, String session) {
        return deleteTableColumn(ctx, tableName, columnName, session, null);
    }

    @Action(id = "delete_table_column", name = "Delete table column", category = "Tables", description = "Remove a column from an Excel table and move the table cells to its right back by one.",
            panel = "table, (Column: By header = column_name / By position = column_position) | session")
    public Map<String, Object> deleteTableColumn(ActionContext ctx,
            @Input(name = "table", type = OoaType.STRING, description = "Excel table name, e.g. Table1.") String tableName,
            @Input(name = "column_name", type = OoaType.STRING, required = false, description = "Header of the column to remove.") String columnName,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "column_position", type = OoaType.NUMBER, required = false, min = 1, description = "Position of the column to remove: 1 is the table's first column.") Integer columnPosition) {
        XSSFWorkbook wb = xlsx(session(ctx, session), "Excel tables");
        XSSFTable t = table(wb, tableName);
        int idx;
        if (columnName != null && !columnName.isBlank()) {
            idx = t.findColumnIndex(columnName);
            if (idx < 0) throw new ActionException("EXCEL.BAD_COLUMN", "Table '" + tableName + "' has no column '" + columnName + "'", "Check the header text.");
        } else if (columnPosition != null) {
            if (columnPosition < 1 || columnPosition > t.getColumnCount())
                throw new ActionException("EXCEL.BAD_POSITION", "Table '" + tableName + "' has no column " + columnPosition, "Use a position between 1 and " + t.getColumnCount() + ".");
            idx = columnPosition - 1;
        } else throw new ActionException("EXCEL.BAD_COLUMN", "No column was given", "Fill in the column's header or its position.");
        if (t.getColumnCount() == 1) throw new ActionException("EXCEL.LAST_COLUMN", "A table must keep at least one column", "Delete the whole table range instead.");
        XSSFSheet sh = t.getXSSFSheet();
        CellReference a = t.getStartCellReference(), b = t.getEndCellReference();
        int at = a.getCol() + idx;
        for (int r = a.getRow(); r <= b.getRow(); r++) {
            Row row = row(sh, r);
            for (int c = at; c < b.getCol(); c++) copyCell(row.getCell(c + 1), row, c);
            copyCell(null, row, b.getCol());
        }
        t.removeColumn(idx);
        t.setArea(new AreaReference(a, new CellReference(b.getRow(), b.getCol() - 1), SpreadsheetVersion.EXCEL2007));
        t.updateHeaders();
        return Map.of();
    }

    // ------------------------------------------------------------------------------------------------
    // Links to other workbooks
    // ------------------------------------------------------------------------------------------------

    private static final java.util.regex.Pattern EXTERNAL = java.util.regex.Pattern.compile("\\[[^\\]]+\\]");

    private static List<Cell> externalFormulaCells(Workbook wb) {
        List<Cell> out = new ArrayList<>();
        for (int i = 0; i < wb.getNumberOfSheets(); i++) for (Row r : wb.getSheetAt(i)) for (Cell c : r)
            if (c.getCellType() == CellType.FORMULA && EXTERNAL.matcher(c.getCellFormula()).find()) out.add(c);
        return out;
    }

    @Action(id = "get_links", name = "Get workbook links", category = "Links", idempotent = true, description = "List the other workbooks this workbook's formulas refer to and the cells that use them.",
            panel = "session")
    @Output(name = "links", type = OoaType.LIST, description = "Linked workbook file names, as written (Prices 2025.xlsx), ready for change_link and break_links.")
    @Output(name = "cells", type = OoaType.LIST, description = "Cells with external formulas, as Sheet!A1.")
    @Output(name = "table", type = OoaType.TABLE, description = "One row per cell with an external formula: sheet, cell, formula.")
    public Map<String, Object> getLinks(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        WorkbookSession s = session(ctx, session);
        Set<Object> links = new LinkedHashSet<>();
        if (s.wb instanceof XSSFWorkbook x) for (ExternalLinksTable t : x.getExternalLinksTable()) links.add(WorkbookLinks.display(t.getLinkedFileName()));   // RU-048
        List<Object> cells = new ArrayList<>(), rows = new ArrayList<>();
        for (Cell c : externalFormulaCells(s.wb)) {
            cells.add(c.getSheet().getSheetName() + "!" + addr(c.getRowIndex(), c.getColumnIndex()));
            rows.add(new ArrayList<>(List.of(c.getSheet().getSheetName(), addr(c.getRowIndex(), c.getColumnIndex()), "=" + c.getCellFormula())));
            if (!(s.wb instanceof XSSFWorkbook)) {
                var m = EXTERNAL.matcher(c.getCellFormula());
                while (m.find()) links.add(m.group().substring(1, m.group().length() - 1));
            }
        }
        return out("links", new ArrayList<>(links), "cells", cells, "table", Values.table(List.of("sheet", "cell", "formula"), rows));
    }

    public Map<String, Object> breakLinks(ActionContext ctx, String session) { return breakLinks(ctx, session, null); }

    /** True when a linked file name refers to the given path or file name (compared case-insensitively on the file name; %20 and the like read). */
    private static boolean sameLink(String linked, String wanted) { return WorkbookLinks.same(linked, wanted); }

    @Action(id = "add_link", name = "Link another workbook", category = "Links",
            description = "Link this workbook to another workbook, so formulas can refer to its cells, e.g. ='[Prices.xlsx]Prices'!B2; Excel reads the values from that file when it updates links.",
            panel = "workbook | session")
    @Output(name = "number", type = OoaType.NUMBER, description = "The link's number in the workbook (1 for the first link); the same number when the workbook was linked already.")
    public Map<String, Object> addLink(ActionContext ctx,
            @Input(name = "workbook", type = OoaType.STRING, example = "Prices 2025.xlsx",
                    description = "The other workbook's file name (in the same folder) or full path; formulas name it by its file name in square brackets. Network shares and paths with .. are refused.") String workbook,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        XSSFWorkbook wb = xlsx(session(ctx, session), "Linking workbooks");
        if (workbook == null || workbook.isBlank()) throw new ActionException("EXCEL.BAD_LINK", "The workbook to link is empty", "Give the other workbook's file name, e.g. Prices.xlsx.");
        WorkbookLinks.checkTarget(workbook);
        org.apache.poi.ss.usermodel.Workbook values = null;   // the other workbook's values, when it is there to read
        try {
            Path f = ctx.resolvePath(workbook.strip());
            if (Files.isRegularFile(f)) try (InputStream in = Files.newInputStream(f)) { values = WorkbookFactory.create(in); }
        } catch (IOException | RuntimeException e) { ctx.warn("Linked " + workbook + " without reading its values now: " + e.getMessage()); }
        return out("number", n(WorkbookLinks.add(wb, workbook, values)));   // RU-047
    }

    @Action(id = "break_links", name = "Break workbook links", category = "Links",
            description = "Replace formulas that refer to other workbooks, or to one chosen workbook, with their last calculated values.",
            panel = "(Links: All links = / One link = link) | session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of formulas replaced by values.")
    public Map<String, Object> breakLinks(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "link", type = OoaType.STRING, required = false, description = "Only break links to this workbook (path or file name as listed by get_links); all links when empty.") String link) {
        WorkbookSession s = session(ctx, session);
        List<Cell> cells = externalFormulaCells(s.wb);
        if (link != null && !link.isBlank()) {
            Set<String> markers = new HashSet<>();
            if (s.wb instanceof XSSFWorkbook x) {
                List<ExternalLinksTable> ts = x.getExternalLinksTable();
                for (int i = 0; i < ts.size(); i++) if (sameLink(ts.get(i).getLinkedFileName(), link)) markers.add("[" + (i + 1) + "]");
            }
            cells.removeIf(c -> {
                if (c instanceof XSSFCell xc && xc.getCTCell().isSetF()) {  // the stored formula refers to linked books by number, e.g. [1]
                    var m = EXTERNAL.matcher(xc.getCTCell().getF().getStringValue());
                    while (m.find()) if (markers.contains(m.group())) return false;
                }
                var m = EXTERNAL.matcher(c.getCellFormula());
                while (m.find()) if (markers.contains(m.group()) || sameLink(m.group().substring(1, m.group().length() - 1), link)) return false;
                return true;
            });
            for (Cell c : cells) c.removeFormula();
            // RU-049: a link nothing refers to any more leaves the file, so get_links no longer lists it
            if (s.wb instanceof XSSFWorkbook x) for (int i = x.getExternalLinksTable().size() - 1; i >= 0; i--)
                if (sameLink(x.getExternalLinksTable().get(i).getLinkedFileName(), link) && !WorkbookLinks.inUse(x, i)) WorkbookLinks.remove(x, i);
            return out("count", n(cells.size()));
        }
        for (Cell c : cells) c.removeFormula();  // keeps the cached result as a plain value
        if (s.wb instanceof XSSFWorkbook x) {   // RU-049: the links themselves go too, not only the reference list
            for (int i = x.getExternalLinksTable().size() - 1; i >= 0; i--) if (!WorkbookLinks.inUse(x, i)) WorkbookLinks.remove(x, i);
            if (x.getExternalLinksTable().isEmpty() && x.getCTWorkbook().isSetExternalReferences()) x.getCTWorkbook().unsetExternalReferences();
        }
        return out("count", n(cells.size()));
    }

    @Action(id = "change_link", name = "Change workbook link", category = "Links",
            description = "Point the links to one source workbook at another file; the new file should have the same sheets and cells.",
            panel = "old_link, new_link | session")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of links changed.")
    public Map<String, Object> changeLink(ActionContext ctx,
            @Input(name = "old_link", type = OoaType.STRING, description = "Current source workbook (path or file name as listed by get_links).") String oldLink,
            @Input(name = "new_link", type = OoaType.STRING, description = "Path or file name of the new source workbook.") String newLink,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        XSSFWorkbook wb = xlsx(session(ctx, session), "Changing workbook links");
        if (newLink == null || newLink.isBlank()) throw new ActionException("EXCEL.BAD_LINK", "The new link is empty", "Give the path of the new source workbook.");
        WorkbookLinks.checkTarget(newLink);
        int n = 0;
        String stored = WorkbookLinks.stored(newLink);   // RU-048: a valid target even with spaces
        for (ExternalLinksTable t : wb.getExternalLinksTable()) if (sameLink(t.getLinkedFileName(), oldLink)) { t.setLinkedFileName(stored); n++; }
        if (n == 0) throw new ActionException("EXCEL.NO_LINK", "The workbook has no link to '" + oldLink + "'", "Use get_links to see the linked workbooks.");
        for (Cell c : externalFormulaCells(wb)) {  // formulas that name the book instead of numbering it, e.g. [prices.xlsx]Sheet1!A1
            if (!(c instanceof XSSFCell xc) || !xc.getCTCell().isSetF()) continue;
            String f = xc.getCTCell().getF().getStringValue();
            var m = EXTERNAL.matcher(f);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String inner = m.group().substring(1, m.group().length() - 1);
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(!inner.matches("\\d+") && sameLink(inner, oldLink) ? "[" + stored + "]" : m.group()));
            }
            m.appendTail(sb);
            if (!sb.toString().equals(f)) xc.getCTCell().getF().setStringValue(sb.toString());
        }
        return out("count", n(n));
    }

    // ------------------------------------------------------------------------------------------------
    // Sensitivity labels (Microsoft Information Protection custom properties)
    // ------------------------------------------------------------------------------------------------

    @Action(id = "get_sensitivity_label", name = "Get sensitivity label", category = "Sensitivity", idempotent = true,
            description = "Read the sensitivity label stored in the workbook's MSIP_Label custom document properties.",
            panel = "session")
    @Output(name = "label_id", type = OoaType.STRING, description = "Label GUID; empty when no label is set.")
    @Output(name = "name", type = OoaType.STRING, description = "Label name as stored in the file.")
    @Output(name = "site_id", type = OoaType.STRING, description = "Tenant (site) id the label belongs to.")
    @Output(name = "method", type = OoaType.STRING, description = "How it was applied: Standard or Privileged.")
    @Output(name = "has_label", type = OoaType.BOOLEAN, description = "True when an enabled label was found.")
    public Map<String, Object> getSensitivityLabel(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        XSSFWorkbook wb = xlsx(session(ctx, session), "Sensitivity labels");
        return Msip.read(wb.getProperties().getCustomProperties());
    }

    @Action(id = "set_sensitivity_label", name = "Set sensitivity label", category = "Sensitivity",
            description = "Write a sensitivity label into the workbook's MSIP_Label custom properties, replacing any earlier label; this marks the file but does not encrypt it.",
            panel = "label_id, site_id, method | name, session")
    public Map<String, Object> setSensitivityLabel(ActionContext ctx,
            @Input(name = "label_id", type = OoaType.STRING, acceptsCredential = true, description = "Label GUID from your organisation's compliance centre; it may come from the vault.") String labelId,
            @Input(name = "site_id", type = OoaType.STRING, description = "Tenant (site) GUID the label belongs to.") String siteId,
            @Input(name = "name", type = OoaType.STRING, required = false, description = "Label display name, e.g. Confidential.") String name,
            @Input(name = "method", type = OoaType.STRING, required = false, defaultValue = "\"Standard\"", enumValues = {"Standard", "Privileged"}, description = "Standard for a default label, Privileged for one chosen by a person.") String method,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session) {
        XSSFWorkbook wb = xlsx(session(ctx, session), "Sensitivity labels");
        Msip.write(wb.getProperties().getCustomProperties(), labelId, siteId, name, method, "EXCEL");
        return Map.of();
    }

    // ------------------------------------------------------------------------------------------------
    // Save as
    // ------------------------------------------------------------------------------------------------

    public Map<String, Object> saveAs(ActionContext ctx, String path, String format, String sheet, String session) {
        return saveAs(ctx, path, format, sheet, session, true, null);
    }

    @Action(id = "save_as", name = "Save as", category = "Workbook", capabilities = "filesystem",
            description = "Save the workbook to a new file as xlsx, xls or csv, optionally password-protected; after xlsx or xls the session continues on the new file.",
            panel = "path, overwrite, format, sheet | password, session")
    public Map<String, Object> saveAs(ActionContext ctx,
            @Input(name = "path", type = OoaType.FILE, description = "Target file path.") String path,
            @Input(name = "format", type = OoaType.STRING, required = false, enumValues = {"xlsx", "xls", "csv"}, description = "File format; taken from the file extension when empty.") String format,
            @Input(name = "sheet", type = OoaType.STRING, required = false, visibleWhen = "format=csv", description = "Sheet written for csv; active sheet when empty.") String sheet,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"excel\"", description = "Workbook session.") String session,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "true", newStepDefault = "false", description = "Replace a file that already exists at the target path; false stops with EXCEL.EXISTS.") boolean overwrite,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false,
                    description = "Encrypt the new xlsx or xls file with this password; later saves keep it. Not used for csv.") Object password) {
        WorkbookSession s = session(ctx, session);
        Path target = ctx.resolvePath(path);
        if (!overwrite && Files.exists(target)) throw new ActionException("EXCEL.EXISTS", "A file already exists at " + target, "Set overwrite to true or choose another path.");
        refuseReadOnly(s, target);
        String pw = OfficeCrypto.secret(password);
        String fmt = format == null || format.isBlank() ? extension(target) : format.toLowerCase(Locale.ROOT);
        try {
            if (target.getParent() != null) Files.createDirectories(target.getParent());
            switch (fmt) {
                case "csv" -> writeCsv(s, sheet(s, sheet), target, s.csvDelimiter != null ? s.csvDelimiter : ',');
                case "xlsx", "xls" -> {
                    boolean wantX = fmt.equals("xlsx");
                    Workbook wb = s.wb;
                    if (wantX != (wb instanceof XSSFWorkbook)) {
                        wb = wantX ? new XSSFWorkbook() : new org.apache.poi.hssf.usermodel.HSSFWorkbook();
                        for (int i = 0; i < s.wb.getNumberOfSheets(); i++) {
                            Sheet dst = wb.createSheet(s.wb.getSheetName(i));
                            copySheetInto(s.wb.getSheetAt(i), dst);
                            if (s.wb.isSheetHidden(i)) wb.setSheetHidden(i, true);
                        }
                        wb.setActiveSheet(s.wb.getActiveSheetIndex());
                    }
                    if (wb != s.wb) { try { s.wb.close(); } catch (IOException ignored) { } s.wb = wb; }
                    String keep = pw != null ? pw : s.password;
                    writeFile(s, target, keep);
                    s.path = target;
                    s.password = keep;
                    s.readOnly = false;
                }
                default -> throw new ActionException("EXCEL.BAD_FORMAT", "Unsupported format '" + fmt + "'", "Use xlsx, xls or csv.");
            }
        } catch (IOException e) {
            throw new ActionException("EXCEL.SAVE_FAILED", "Cannot save " + target + ": " + e.getMessage(), "Close the file if it is open in Excel.", true);
        }
        return Map.of();
    }

    private static String extension(Path p) {
        String n = p.getFileName().toString();
        int dot = n.lastIndexOf('.');
        return dot < 0 ? "xlsx" : n.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
