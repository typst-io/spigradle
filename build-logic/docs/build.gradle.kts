plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(project(":catalog"))
    implementation(libs.dokka.plugin)
    implementation(libs.dokka.versioning)
}
