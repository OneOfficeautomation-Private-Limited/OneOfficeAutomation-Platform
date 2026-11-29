// Control Room: central web console and API (users, repository, devices, runs, schedules, triggers, vault, audit).
// Storage is JDBC: embedded H2 by default (no setup); SQL Server or PostgreSQL in production (config/ooa-db.properties).
dependencies {
    implementation(project(":packages"))
    // every toolkit group: One CommandCenter checks agents against, and runs (serverless), every first-party toolkit
    runtimeOnly(project(":toolkits-microsoft"))
    runtimeOnly(project(":toolkits-google"))
    runtimeOnly(project(":toolkits-enterprise"))
    runtimeOnly(project(":toolkits-cloud-data"))
    runtimeOnly(project(":toolkits-ai"))
    runtimeOnly(project(":toolkits-devops"))
    // One Chat's engines and conversation rules; this module provides its ChatPlatform (Chat.java)
    implementation(project(":conversation"))
    // work items from Excel workbooks
    implementation("org.apache.poi:poi-ooxml:5.3.0")
    runtimeOnly("com.h2database:h2:2.5.252")
    runtimeOnly("org.postgresql:postgresql:42.7.15")
    runtimeOnly("com.microsoft.sqlserver:mssql-jdbc:13.6.2.jre11")
    testRuntimeOnly("com.h2database:h2:2.5.252")
    // tests only: an in-memory LDAP directory for sign-in with Active Directory or LDAP (the server uses the JDK's own client)
    testImplementation("com.unboundid:unboundid-ldapsdk:7.0.6")
}
