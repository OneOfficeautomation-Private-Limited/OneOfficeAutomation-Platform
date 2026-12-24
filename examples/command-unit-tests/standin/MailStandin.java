import com.icegreen.greenmail.util.*;

/**
 * A mail server for the Email agent: IMAP on 3143, POP3 on 3110 and SMTP on 3025 of this computer only, without
 * encryption. One mailbox, bot@sample.test, kept in memory; its password comes from UT_MAIL_PASSWORD. Nothing is
 * passed on to other servers. Start it with tools/mail.py.
 */
public class MailStandin {
    public static void main(String[] a) throws Exception {
        String host = "127.0.0.1", pw = System.getenv("UT_MAIL_PASSWORD");
        if (pw == null || pw.isBlank()) throw new IllegalStateException("UT_MAIL_PASSWORD is not set");
        GreenMail g = new GreenMail(new ServerSetup[]{new ServerSetup(3143, host, "imap"), new ServerSetup(3110, host, "pop3"), new ServerSetup(3025, host, "smtp")});
        g.start();
        g.setUser("bot@sample.test", "bot@sample.test", pw);
        System.out.println("mail stand-in ready");
        Thread.currentThread().join();
    }
}
