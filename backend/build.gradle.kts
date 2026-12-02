plugins {
	java
	jacoco
	id("org.springframework.boot") version "4.2.0"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "de.uniwue.zpd.dachs.larex"
description = "backend"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

repositories {
	mavenCentral()
}

val pageAudit: SourceSet = sourceSets.create("pageAudit") {
	compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output
	runtimeClasspath += sourceSets.main.get().output + sourceSets.test.get().output
}

configurations[pageAudit.implementationConfigurationName].extendsFrom(configurations.implementation.get())
configurations[pageAudit.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())

dependencies {
	implementation("com.maxnth:page4j:1.2.0")
	implementation("com.github.ben-manes.caffeine:caffeine:3.3.1")
	implementation("org.apache.httpcomponents.client5:httpclient5")

	implementation("org.springframework.boot:spring-boot-starter-cache")
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-mail")
	implementation("org.springframework.boot:spring-boot-starter-oauth2-client")
	implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-web")
	implementation("org.springframework.boot:spring-boot-starter-websocket")
	implementation("tools.jackson.dataformat:jackson-dataformat-yaml")
    implementation("org.keycloak:keycloak-admin-client:26.0.13")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("net.coobird:thumbnailator:0.4.21")
	implementation("com.twelvemonkeys.imageio:imageio-webp:3.15.3")
	implementation("com.lopcode.vips-ffm:vips-ffm-core:1.11.1")
	implementation("org.apache.pdfbox:pdfbox:3.0.8")
	implementation("org.apache.pdfbox:xmpbox:3.0.8")
	implementation("org.apache.poi:poi-ooxml:5.5.1")
	implementation("net.sf.saxon:Saxon-HE:12.10")
	developmentOnly("org.springframework.boot:spring-boot-devtools")
	runtimeOnly("org.flywaydb:flyway-database-postgresql")
	runtimeOnly("org.postgresql:postgresql")
	testImplementation("org.springframework.boot:spring-boot-starter-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("com.tngtech.archunit:archunit-junit5:1.5.1")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val homebrewLibvips = file("/opt/homebrew/lib/libvips.dylib")

fun JavaForkOptions.enableLibvips() {
	jvmArgs("--enable-native-access=ALL-UNNAMED")
	if (homebrewLibvips.exists()) {
		systemProperty("vipsffm.libpath.vips.override", homebrewLibvips.path)
		systemProperty("vipsffm.libpath.glib.override", "/opt/homebrew/lib/libglib-2.0.dylib")
		systemProperty("vipsffm.libpath.gobject.override", "/opt/homebrew/lib/libgobject-2.0.dylib")
	}
}

tasks.withType<Test> {
	useJUnitPlatform()
	maxHeapSize = "2g"
	maxParallelForks = 2
	systemProperty("spring.config.additional-location", "optional:classpath:/application-test-overrides.yaml")
	enableLibvips()
}

jacoco {
	toolVersion = "0.8.16"
}

tasks.jacocoTestReport {
	reports {
		xml.required = true
		html.required = true
	}
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
	// Backups and imports are throughput-heavy; C1-only optimized launch makes them pathologically slow in dev.
	optimizedLaunch.set(false)
	enableLibvips()
}

tasks.register<JavaExec>("pageAudit") {
	group = "verification"
	description = "Loads and saves every PAGE XML file under a directory without changing it and reports what LAREX and the strict page4j reader would change (-Pdir=<path> [-Preport=<file>] [-Pbaseline=<file>])"
	classpath = pageAudit.runtimeClasspath
	mainClass = "de.uniwue.zpd.dachs.larex.backend.pageaudit.PageXmlStorageAudit"
	javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
	maxHeapSize = "2g"
	args(listOfNotNull(
		providers.gradleProperty("dir").orNull,
		providers.gradleProperty("report").orNull?.let { "--report=$it" },
		providers.gradleProperty("baseline").orNull?.let { "--baseline=$it" }
	))
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
	manifest {
		attributes("Enable-Native-Access" to "ALL-UNNAMED")
	}
}

tasks.register("resolveDependencies") {
	val resolvable = configurations.filter { it.isCanBeResolved }
	doLast {
		resolvable.forEach { it.resolve() }
	}
}
