"""Starts the mail stand-in (standin/MailStandin.java) for UT Email: python tools/mail.py; stop it with Ctrl+C.

The mail server classes (GreenMail, a test library of the platform) come from the Gradle cache of this computer.
Run the agent with mail_host=127.0.0.1, imap_port=3143, smtp_port=3025.
"""
import glob
import os
import subprocess
import sys

import run

JARS = ("com.icegreen/greenmail/2.1.2", "org.eclipse.angus/jakarta.mail/2.0.3", "org.eclipse.angus/angus-activation/2.0.2",
        "jakarta.activation/jakarta.activation-api/2.1.3", "org.slf4j/slf4j-api/2.0.9", "junit/junit/4.13.2")
cache = os.path.expanduser("~/.gradle/caches/modules-2/files-2.1/")
jars = [next(iter(j for j in glob.glob(cache + p + "/*/*.jar") if "sources" not in j), None) for p in JARS]
if None in jars:
    sys.exit("Build the platform first (gradlew :packages-email:test): not in the Gradle cache: "
             + ", ".join(p for p, j in zip(JARS, jars) if j is None))
env = dict(os.environ, UT_MAIL_PASSWORD=run.env()["OOA_SECRET_UNIT_TESTS_EMAIL_PASSWORD"])
sys.exit(subprocess.call(["java", "-cp", os.pathsep.join(jars), os.path.join(run.HERE, "..", "standin", "MailStandin.java")], env=env))
