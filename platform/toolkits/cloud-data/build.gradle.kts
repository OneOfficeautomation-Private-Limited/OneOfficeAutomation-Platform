// The cloud-data toolkits, a toolkit group (docs/architecture/13-modules.md, phase 5). FirstPartyPackages finds it with
// ServiceLoader; the classes stay in the Java package com.oneofficeautomation.packages, so they use core's helpers.
// The tests use the core toolkits' test kit (PackagesTest, ConnectorsTest and the other shared helpers).
evaluationDependsOn(":packages")
val coreTestKit = project(":packages").the<SourceSetContainer>()["test"].output
dependencies {
    api(project(":packages"))
    testImplementation(coreTestKit)
    testImplementation("org.apache.sshd:sshd-core:2.20.1")
    testRuntimeOnly("com.h2database:h2:2.5.252")
    testRuntimeOnly("org.hsqldb:hsqldb:2.7.4")
}
