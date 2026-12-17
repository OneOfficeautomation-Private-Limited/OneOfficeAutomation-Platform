package com.oneofficeautomation.packages;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * The parts every converter script shares when it drives Microsoft Word or PowerPoint in the background (RU-045,
 * RU-046): how it starts the application, how it closes only what it opened, and what is left to clean up when a
 * conversion runs out of time.
 */
final class OfficeAutomation {
    private OfficeAutomation() {}

    /** Word: every New-Object starts a hidden Word of its own, so the script always quits it. */
    static final String WORD_START = String.join("\n",
            "$no = 0; $d = $null",
            "$w = New-Object -ComObject Word.Application",
            "");

    /**
     * Word clean-up. Each step stands on its own: one that fails (a dialog, a document Word cannot close) used to skip
     * the Quit and leave a hidden WINWORD.EXE running.
     */
    static final String WORD_END = String.join("\n",
            "} finally {",
            "  try { if ($d) { $d.Close([ref]$no) } } catch { }",
            "  try { $w.Quit([ref]$no) } catch { }",
            "  try { if ($d) { [void][Runtime.InteropServices.Marshal]::ReleaseComObject($d) } } catch { }",
            "  try { [void][Runtime.InteropServices.Marshal]::ReleaseComObject($w) } catch { }",
            "}",
            "");

    /**
     * PowerPoint runs once per user: New-Object joins the PowerPoint the user may have open. The script then closes only
     * the presentation it opened and quits PowerPoint only when it started it and nothing else is open in it.
     */
    static final String POWERPOINT_START = String.join("\n",
            "$pres = $null",
            "$started = @(Get-Process POWERPNT -ErrorAction SilentlyContinue).Count -eq 0",
            "$p = New-Object -ComObject PowerPoint.Application",
            // nothing open in it (a PowerPoint still shutting down after an earlier step): quitting at the end loses nothing
            "if ($p.Presentations.Count -eq 0) { $started = $true }",
            "");

    static final String POWERPOINT_END = String.join("\n",
            "} finally {",
            "  try { if ($pres) { $pres.Close() } } catch { }",
            "  try { if ($started -and $p.Presentations.Count -eq 0) { $p.Quit() } } catch { }",
            "  try { if ($pres) { [void][Runtime.InteropServices.Marshal]::ReleaseComObject($pres) } } catch { }",
            "  try { [void][Runtime.InteropServices.Marshal]::ReleaseComObject($p) } catch { }",
            "}",
            "");

    /**
     * After a conversion ran out of time: stops the hidden Word started for it since {@code since} (Word started by
     * automation carries /Automation on its command line; a Word the user opened does not). PowerPoint is left alone,
     * because it may be the user's. Returns how many were stopped.
     */
    static int stopHiddenWord(Instant since) {
        if (!ProcessRunner.WINDOWS) return 0;
        boolean interrupted = Thread.interrupted();   // a stopped run interrupts this thread; clean up first, then pass it on
        try { return stopHiddenWordNow(since); } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }

    private static int stopHiddenWordNow(Instant since) {
        String script = "$n = 0; Get-CimInstance Win32_Process -Filter \"Name='WINWORD.EXE'\" | Where-Object { $_.CommandLine -match '/Automation' -and $_.CreationDate -ge [datetime]::Parse('"
                + since.toString() + "').ToLocalTime() } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue; $n++ }; $n";
        try {
            Process p = new ProcessBuilder(com.oneofficeautomation.sdk.WindowsTools.path("powershell"), "-NoProfile", "-NonInteractive", "-Command", script)
                    .redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            p.waitFor();
            return out.matches("\\d+") ? Integer.parseInt(out) : 0;
        } catch (IOException e) {
            return 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        }
    }

    /** "Microsoft Word" or "Microsoft PowerPoint". */
    static String name(String app) { return app.equals("word") ? "Microsoft Word" : "Microsoft PowerPoint"; }

    /** "5.4 s" for a log line. */
    static String seconds(long startNanos) {
        return String.format(Locale.ROOT, "%.1f s", (System.nanoTime() - startNanos) / 1e9);
    }

    /** Whether the conversion was cut off: it ran out of time, or the step or run was stopped while it worked. */
    static boolean cutOff(RuntimeException e) {
        return e instanceof com.oneofficeautomation.sdk.OoaException o && List.of("PROCESS.TIMEOUT", "RUN.CANCELLED").contains(o.code());
    }

    /**
     * A Word conversion that was cut off leaves the hidden Word it started running (Word is not a child of the script's
     * process, so stopping the script does not stop it): stop it and say so.
     */
    static void afterCutOff(com.oneofficeautomation.sdk.ActionContext ctx, String app, Instant since, RuntimeException e) {
        if (!cutOff(e) || !app.equals("word")) return;
        if (stopHiddenWord(since) > 0) ctx.warn("Stopped the hidden Microsoft Word this conversion started; the conversion did not finish");
    }
}
