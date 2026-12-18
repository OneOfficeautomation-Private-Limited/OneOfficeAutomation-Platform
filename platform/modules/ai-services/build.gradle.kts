// ai-services, a feature module of One CommandCenter (docs/architecture/13-modules.md). It uses the kernel (control-room)
// only through its module contract, com.oneofficeautomation.controlroom.module.
// The tests start a whole One CommandCenter with the module on its class path, with the kernel's test kit.
evaluationDependsOn(":control-room")
val kernelTestKit = project(":control-room").the<SourceSetContainer>()["test"].output
dependencies {
    implementation(project(":control-room"))
    implementation(project(":sdk"))
    // RU-079: the Try and Ask boxes run the very toolkit actions agents run (Prompt Skills, Knowledge Q&A), found at run
    // time through the SDK (ToolkitCall), as the kernel has them: runtime only, never compiled against
    runtimeOnly(project(":toolkits-ai"))

    testImplementation(kernelTestKit)
    testImplementation(project(":packages"))
    testImplementation(project(":runner"))
    testRuntimeOnly(project(":toolkits-ai"))
    testRuntimeOnly("com.h2database:h2:2.5.252")
}
