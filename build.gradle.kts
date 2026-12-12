plugins {
	kotlin("jvm") version "1.9.25"
	kotlin("plugin.spring") version "1.9.25"
	id("org.springframework.boot") version "3.5.10"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "br.com.vinisantosdev"
version = "0.0.1"
description = "P2P Bitcoin trading platform with reactive programming using Spring WebFlux and Kotlin Coroutines."

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(21)
	}
}

repositories {
	mavenCentral()
}

val mockitoAgent by configurations.creating

dependencies {
	implementation("fr.acinq.secp256k1:secp256k1-kmp-jvm:0.15.0")
	runtimeOnly("fr.acinq.secp256k1:secp256k1-kmp-jni-jvm:0.15.0")
	implementation("org.springframework.boot:spring-boot-starter-webflux")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
	implementation("org.springframework.security:spring-security-oauth2-jose")
	implementation("org.springframework.boot:spring-boot-starter-data-redis-reactive")
	implementation("org.springframework.boot:spring-boot-starter-data-r2dbc")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	runtimeOnly("org.postgresql:r2dbc-postgresql")
	testRuntimeOnly("io.r2dbc:r2dbc-h2")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
	implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
	implementation("io.projectreactor.kotlin:reactor-kotlin-extensions")
	implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor")
	implementation("org.jetbrains.kotlin:kotlin-reflect")
	testImplementation("org.springframework.boot:spring-boot-starter-test")
	mockitoAgent("org.mockito:mockito-core") { isTransitive = false }
	testImplementation("io.projectreactor:reactor-test")
}

kotlin {
	compilerOptions {
		freeCompilerArgs.addAll("-Xjsr305=strict")
	}
}

tasks.withType<Test> {
	useJUnitPlatform()
	// Load Mockito at startup on JDK 21 even when dynamic attachment is unavailable.
	jvmArgs("-javaagent:${mockitoAgent.singleFile}")
}
