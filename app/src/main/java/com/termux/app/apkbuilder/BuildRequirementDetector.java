package com.termux.app.apkbuilder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.shared.termux.TermuxConstants;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Intelligent Build Requirement Detection Engine.
 * Inspects actual Android project configuration files and generates a structured,
 * reproducible Build Requirements Manifest with compatibility validation.
 */
public final class BuildRequirementDetector {

    private static final Pattern PAT_WRAPPER_URL = Pattern.compile("distributionUrl\\s*=\\s*(.+)");
    private static final Pattern PAT_GRADLE_VER = Pattern.compile("gradle-([0-9]+\\.[0-9]+(?:\\.[0-9]+)?)-(?:bin|all)\\.zip");
    private static final Pattern PAT_AGP_CLASSPATH = Pattern.compile("com\\.android\\.tools\\.build:gradle:([0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.]+)?)");
    private static final Pattern PAT_AGP_PLUGIN = Pattern.compile("id\\s*\\(?\\s*[\"']com\\.android\\.(?:application|library)[\"']\\s*\\)?\\s*(?:version\\s*\\(?\\s*[\"']([^\"']+)[\"']\\s*\\)?)");
    private static final Pattern PAT_TOML_AGP = Pattern.compile("agp\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern PAT_TOML_KOTLIN = Pattern.compile("kotlin\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern PAT_KOTLIN_PLUGIN = Pattern.compile("(?:org\\.jetbrains\\.kotlin\\.android|kotlin-gradle-plugin)[^\\n\"']*[\"':]([0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.]+)?)");
    private static final Pattern PAT_COMPILE_SDK = Pattern.compile("compileSdk(?:Version)?\\s*=?\\s*(?:project\\.properties\\.compileSdkVersion\\.toInteger\\(\\)|(\\d+))");
    private static final Pattern PAT_TARGET_SDK = Pattern.compile("targetSdk(?:Version)?\\s*=?\\s*(?:project\\.properties\\.targetSdkVersion\\.toInteger\\(\\)|(\\d+))");
    private static final Pattern PAT_MIN_SDK = Pattern.compile("minSdk(?:Version)?\\s*=?\\s*(?:project\\.properties\\.minSdkVersion\\.toInteger\\(\\)|(\\d+))");
    private static final Pattern PAT_BUILD_TOOLS = Pattern.compile("buildToolsVersion\\s*=?\\s*[\"']([0-9]+\\.[0-9]+\\.[0-9]+)[\"']");
    private static final Pattern PAT_NDK_VERSION = Pattern.compile("ndkVersion\\s*=?\\s*[\"']([0-9]+\\.[0-9]+\\.[0-9]+)[\"']");
    private static final Pattern PAT_CMAKE_VERSION = Pattern.compile("cmake\\s*\\{[^}]*version\\s*=?\\s*[\"']([0-9]+\\.[0-9]+\\.[0-9]+)[\"']", Pattern.DOTALL);
    private static final Pattern PAT_JAVA_VER = Pattern.compile("(?:JavaVersion\\.VERSION_(\\d+_\\d+|\\d+)|jvmTarget\\s*=?\\s*[\"'](\\d+(?:\\.\\d+)?)[\"']|jvmToolchain\\s*\\(\\s*(\\d+)\\s*\\))");
    private static final Pattern PAT_DEP_COORD = Pattern.compile("(?:implementation|api|compileOnly|runtimeOnly|kapt|ksp|coreLibraryDesugaring)\\s*\\(?\\s*[\"']([A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.+$-]+)[\"']\\s*\\)?");
    private static final Pattern PAT_PROP_INT = Pattern.compile("^\\s*(compileSdkVersion|targetSdkVersion|minSdkVersion)\\s*=\\s*(\\d+)", Pattern.MULTILINE);
    private static final Pattern PAT_PROP_STR = Pattern.compile("^\\s*(buildToolsVersion|ndkVersion)\\s*=\\s*([0-9.]+)", Pattern.MULTILINE);

    private BuildRequirementDetector() {}

    @NonNull
    public static JSONObject analyzeProject(@NonNull String projectId,
                                            @NonNull File projectDir,
                                            @NonNull String buildType,
                                            @NonNull String outputFormat,
                                            @Nullable GlobalResourceCacheManager cacheManager) {
        JSONObject manifest = new JSONObject();
        String manifestId = "mf_" + UUID.randomUUID().toString().substring(0, 12);
        try {
            manifest.put("manifest_id", manifestId);
            manifest.put("project_id", projectId);
            manifest.put("project_path", projectDir.getAbsolutePath());
            manifest.put("build_type", buildType);
            manifest.put("output_format", outputFormat);
            manifest.put("generated_at", System.currentTimeMillis());

            String wrapperProps = readFileQuietly(new File(projectDir, "gradle/wrapper/gradle-wrapper.properties"));
            String gradleProps = readFileQuietly(new File(projectDir, "gradle.properties"));
            String rootBuild = firstNonEmpty(
                readFileQuietly(new File(projectDir, "build.gradle.kts")),
                readFileQuietly(new File(projectDir, "build.gradle"))
            );
            String appBuild = firstNonEmpty(
                readFileQuietly(new File(projectDir, "app/build.gradle.kts")),
                readFileQuietly(new File(projectDir, "app/build.gradle"))
            );
            String settingsGradle = firstNonEmpty(
                readFileQuietly(new File(projectDir, "settings.gradle.kts")),
                readFileQuietly(new File(projectDir, "settings.gradle"))
            );
            String libsToml = readFileQuietly(new File(projectDir, "gradle/libs.versions.toml"));
            String combinedGradle = rootBuild + "\n" + appBuild + "\n" + settingsGradle + "\n" + libsToml;

            String framework = detectFramework(projectDir, combinedGradle);
            manifest.put("framework", framework);
            manifest.put("build_pipeline", resolveBuildPipeline(framework));

            String gradleVersion = "";
            String gradleDistUrl = "";
            Matcher wm = PAT_WRAPPER_URL.matcher(wrapperProps);
            if (wm.find()) {
                gradleDistUrl = wm.group(1).trim().replace("\\:", ":");
                Matcher gv = PAT_GRADLE_VER.matcher(gradleDistUrl);
                if (gv.find()) gradleVersion = gv.group(1);
            }
            if (gradleVersion.isEmpty()) {
                gradleVersion = "8.7";
                gradleDistUrl = "https://services.gradle.org/distributions/gradle-8.7-bin.zip";
            }

            String agpVersion = detectAgpVersion(combinedGradle);
            if (agpVersion.isEmpty()) agpVersion = inferDefaultAgpForGradle(gradleVersion);

            int requiredJava = detectRequiredJavaVersion(combinedGradle, agpVersion, gradleVersion);
            List<String> installedJdks = detectInstalledJdks();
            boolean hasRequiredJdk = isJdkInstalled(installedJdks, requiredJava);

            JSONObject javaObj = new JSONObject();
            javaObj.put("required_version", String.valueOf(requiredJava));
            javaObj.put("installed_versions", new JSONArray(installedJdks));
            javaObj.put("missing_versions", hasRequiredJdk ? new JSONArray() : new JSONArray(Collections.singletonList(String.valueOf(requiredJava))));
            javaObj.put("java_home", resolveJavaHome(requiredJava));
            manifest.put("java", javaObj);

            JSONObject gradleObj = new JSONObject();
            gradleObj.put("required_version", gradleVersion);
            gradleObj.put("wrapper_present", new File(projectDir, "gradlew").isFile());
            gradleObj.put("distribution_url", gradleDistUrl);
            gradleObj.put("distribution_id", "gradle-" + gradleVersion + "-bin");
            manifest.put("gradle", gradleObj);

            JSONObject agpObj = new JSONObject();
            agpObj.put("required_version", agpVersion);
            agpObj.put("min_gradle_version", minGradleForAgp(agpVersion));
            agpObj.put("min_jdk_version", minJdkForAgp(agpVersion));
            manifest.put("android_gradle_plugin", agpObj);

            Map<String, String> propsMap = parseGradleProps(gradleProps);
            int compileSdk = parseSdkInt(appBuild, PAT_COMPILE_SDK, parseIntOrDefault(propsMap.get("compileSdkVersion"), 35));
            int targetSdk = parseSdkInt(appBuild, PAT_TARGET_SDK, parseIntOrDefault(propsMap.get("targetSdkVersion"), compileSdk));
            int minSdk = parseSdkInt(appBuild, PAT_MIN_SDK, parseIntOrDefault(propsMap.get("minSdkVersion"), 24));
            String buildTools = detectPatternGroup(appBuild, PAT_BUILD_TOOLS);
            if (buildTools.isEmpty()) buildTools = propsMap.getOrDefault("buildToolsVersion", compileSdk + ".0.0");

            JSONObject sdkObj = new JSONObject();
            sdkObj.put("compile_sdk", compileSdk);
            sdkObj.put("target_sdk", targetSdk);
            sdkObj.put("min_sdk", minSdk);
            sdkObj.put("platform_package", "platforms;android-" + compileSdk);
            sdkObj.put("build_tools", buildTools);
            sdkObj.put("build_tools_package", "build-tools;" + buildTools);
            sdkObj.put("platform_tools", true);
            sdkObj.put("cmdline_tools", true);
            manifest.put("android_sdk", sdkObj);

            String kotlinVersion = detectKotlinVersion(combinedGradle);
            boolean usesKotlin = !kotlinVersion.isEmpty() || combinedGradle.contains("kotlin") || hasFilesWithExt(projectDir, ".kt");
            boolean usesCompose = combinedGradle.contains("compose") || combinedGradle.contains("androidx.compose");

            Set<String> dependencies = new LinkedHashSet<>();
            Matcher dm = PAT_DEP_COORD.matcher(combinedGradle);
            while (dm.find()) dependencies.add(dm.group(1));
            Set<String> repositories = detectRepositories(combinedGradle);

            JSONArray depArr = new JSONArray();
            for (String dep : dependencies) depArr.put(dep);
            manifest.put("dependencies", depArr);
            manifest.put("repositories", new JSONArray(repositories));
            manifest.put("uses_kotlin", usesKotlin);
            manifest.put("kotlin_version", kotlinVersion);
            manifest.put("uses_compose", usesCompose);

            List<JSONObject> nativeTools = new ArrayList<>();
            boolean hasCmake = combinedGradle.contains("cmake") || hasNamedFile(projectDir, "CMakeLists.txt");
            boolean hasNdk = hasCmake || combinedGradle.contains("ndkBuild") || combinedGradle.contains("ndkVersion") || hasNamedFile(projectDir, "Android.mk");
            String ndkVersion = detectPatternGroup(combinedGradle, PAT_NDK_VERSION);
            if (ndkVersion.isEmpty()) ndkVersion = propsMap.getOrDefault("ndkVersion", "");
            String cmakeVersion = detectPatternGroup(combinedGradle, PAT_CMAKE_VERSION);

            if (hasNdk) {
                nativeTools.add(makeTool("ndk", "Android NDK", ndkVersion.isEmpty() ? "27.2.12479018" : ndkVersion));
                String hostArch = System.getProperty("os.arch", "").toLowerCase(Locale.US);
                if (hostArch.contains("aarch64") || hostArch.contains("arm64")) {
                    nativeTools.add(makeTool("clang", "Clang Native C/C++ Compiler", "latest"));
                    nativeTools.add(makeTool("lld", "LLD Native Linker", "latest"));
                }
            }
            if (hasCmake) {
                nativeTools.add(makeTool("cmake", "CMake", cmakeVersion.isEmpty() ? "3.22.1" : cmakeVersion));
                nativeTools.add(makeTool("ninja", "Ninja", "1.12.1"));
            }
            nativeTools.add(makeTool("aapt2", "AAPT2", buildTools));
            nativeTools.add(makeTool("d8_r8", "D8/R8 Dexer", buildTools));
            nativeTools.add(makeTool("zipalign", "Zipalign", buildTools));
            nativeTools.add(makeTool("apksigner", "APK Signer", buildTools));

            JSONArray nativeArr = new JSONArray();
            for (JSONObject nt : nativeTools) nativeArr.put(nt);
            manifest.put("native_tools", nativeArr);

            JSONArray compatIssues = validateCompatibility(
                requiredJava, gradleVersion, gradleDistUrl, agpVersion,
                compileSdk, targetSdk, minSdk, hasNdk
            );

            // Detect project build scripts (read-only static inspection + hash-pinned trust status)
            JSONObject buildScriptsSummary = BuildScriptManager.buildDetectionSummary(projectDir, buildType, outputFormat);
            manifest.put("build_scripts", buildScriptsSummary);
            if (buildScriptsSummary.optBoolean("has_scripts", false)) {
                String recScript = buildScriptsSummary.optString("selected_script", "");
                JSONArray detectedScripts = buildScriptsSummary.optJSONArray("scripts");
                if (detectedScripts != null) {
                    for (int si = 0; si < detectedScripts.length(); si++) {
                        JSONObject sc = detectedScripts.optJSONObject(si);
                        if (sc == null || !recScript.equals(sc.optString("path"))) continue;
                        if (sc.optBoolean("hash_changed", false)) {
                            compatIssues.put(makeIssue("WARNING", "BUILD_SCRIPT_MODIFIED",
                                "Build script '" + recScript + "' changed since last approval — review and re-approve before running."));
                        }
                        JSONArray missingCli = sc.optJSONArray("missing_tools");
                        if (missingCli != null && missingCli.length() > 0) {
                            StringBuilder msb = new StringBuilder();
                            for (int mi = 0; mi < missingCli.length(); mi++) {
                                if (mi > 0) msb.append(", ");
                                msb.append(missingCli.optString(mi));
                            }
                            compatIssues.put(makeIssue("WARNING", "BUILD_SCRIPT_MISSING_TOOLS",
                                "Script '" + recScript + "' references Termux tool(s) not yet installed: " + msb));
                        }
                        break;
                    }
                }
            }
            manifest.put("compatibility_issues", compatIssues);

            List<JSONObject> requiredItems = buildNormalizedRequirementList(
                requiredJava, gradleVersion, gradleDistUrl, agpVersion,
                compileSdk, buildTools, usesKotlin, kotlinVersion,
                dependencies, nativeTools, framework
            );

            JSONArray missingArr = new JSONArray();
            JSONArray cachedArr = new JSONArray();
            JSONArray classifiedItems = new JSONArray();

            for (JSONObject item : requiredItems) {
                if (cacheManager != null) {
                    GlobalResourceCacheManager.CacheLookupResult lookup = cacheManager.classifyRequirement(
                        item.optString("resource_type"),
                        item.optString("resource_name"),
                        item.optString("required_version"),
                        item.optString("source_url")
                    );
                    item.put("classification", lookup.classification.name());
                    item.put("cache_resource_id", lookup.cacheResourceId);
                    item.put("storage_location", lookup.storageLocation);
                    item.put("checksum", lookup.checksum);
                    item.put("detail", lookup.detail);
                    if (lookup.isReusable()) {
                        cachedArr.put(item.optString("resource_name") + " (" + item.optString("required_version") + ")");
                    } else {
                        missingArr.put(item.optString("resource_name") + " (" + item.optString("required_version") + ")");
                    }
                } else {
                    item.put("classification", GlobalResourceCacheManager.MatchClassification.MISSING.name());
                    missingArr.put(item.optString("resource_name") + " (" + item.optString("required_version") + ")");
                }
                classifiedItems.put(item);
            }

            manifest.put("required_resources", classifiedItems);
            manifest.put("cached_resources", cachedArr);
            manifest.put("missing_resources", missingArr);
            manifest.put("cache_hit_count", cachedArr.length());
            manifest.put("cache_miss_count", missingArr.length());
            manifest.put("download_required", missingArr.length() > 0);
            manifest.put("offline_compatible", missingArr.length() == 0);
            manifest.put("ready_to_build", missingArr.length() == 0 && !hasBlockingCompatibilityError(compatIssues));
        } catch (Exception e) {
            try {
                manifest.put("error", e.getMessage());
                manifest.put("ready_to_build", false);
            } catch (Exception ignored) {
            }
        }
        return manifest;
    }

    @NonNull
    private static List<JSONObject> buildNormalizedRequirementList(
            int requiredJava, @NonNull String gradleVersion, @NonNull String gradleDistUrl,
            @NonNull String agpVersion, int compileSdk, @NonNull String buildTools,
            boolean usesKotlin, @NonNull String kotlinVersion, @NonNull Set<String> dependencies,
            @NonNull List<JSONObject> nativeTools, @NonNull String framework) {
        List<JSONObject> items = new ArrayList<>();
        try {
            items.add(makeReq("jdk", "Java JDK " + requiredJava, String.valueOf(requiredJava),
                "https://packages.termux.dev/apt/termux-main/openjdk-" + requiredJava, "termux-apt"));
            items.add(makeReq("gradle", "Gradle " + gradleVersion, gradleVersion,
                gradleDistUrl, "services.gradle.org"));
            items.add(makeReq("android_sdk_cmdline", "Android SDK cmdline-tools", "latest",
                "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip", "dl.google.com"));
            items.add(makeReq("android_sdk_platform", "Android SDK Platform " + compileSdk, String.valueOf(compileSdk),
                "https://dl.google.com/android/repository/platforms;android-" + compileSdk, "dl.google.com"));
            items.add(makeReq("android_build_tools", "Android Build Tools " + buildTools, buildTools,
                "https://dl.google.com/android/repository/build-tools;" + buildTools, "dl.google.com"));
            items.add(makeReq("android_platform_tools", "Android Platform Tools", "latest",
                "https://dl.google.com/android/repository/platform-tools", "dl.google.com"));
            items.add(makeReq("agp", "Android Gradle Plugin " + agpVersion, agpVersion,
                "https://dl.google.com/dl/android/maven2/com/android/tools/build/gradle/" + agpVersion, "maven.google.com"));

            if (usesKotlin) {
                String kv = kotlinVersion.isEmpty() ? "2.0.21" : kotlinVersion;
                items.add(makeReq("kotlin", "Kotlin Compiler & Stdlib " + kv, kv,
                    "https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/" + kv, "repo1.maven.org"));
            }
            if (!dependencies.isEmpty()) {
                items.add(makeReq("maven_deps", "Maven & AndroidX Dependencies (" + dependencies.size() + ")",
                    dependencies.size() + "_artifacts",
                    "https://repo1.maven.org/maven2/", "repo1.maven.org"));
            }
            for (JSONObject nt : nativeTools) {
                String t = nt.optString("type");
                if ("ndk".equals(t) || "cmake".equals(t) || "ninja".equals(t) || "aapt2".equals(t) || "apksigner".equals(t)
                        || "zipalign".equals(t) || "clang".equals(t) || "lld".equals(t)) {
                    String srcUrl = ("clang".equals(t) || "lld".equals(t))
                        ? ("https://packages-cf.termux.dev/apt/termux-main/" + t)
                        : ("https://dl.google.com/android/repository/" + t + "/" + nt.optString("version"));
                    String repoName = ("clang".equals(t) || "lld".equals(t)) ? "termux-apt" : "official";
                    items.add(makeReq(t, nt.optString("name"), nt.optString("version"), srcUrl, repoName));
                }
            }
            if ("flutter".equals(framework)) {
                items.add(makeReq("flutter", "Flutter SDK", "stable",
                    "https://storage.googleapis.com/flutter_infra_release/releases/stable/linux/", "storage.googleapis.com"));
            } else if ("react_native".equals(framework)) {
                items.add(makeReq("react_native", "React Native / Node Build Toolchain", "lts",
                    "https://packages.termux.dev/apt/termux-main/nodejs-lts", "termux-apt"));
            }
        } catch (Exception ignored) {
        }
        return items;
    }

    @NonNull
    private static JSONObject makeReq(@NonNull String type, @NonNull String name, @NonNull String version,
                                      @NonNull String sourceUrl, @NonNull String repo) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", "req_" + UUID.randomUUID().toString().substring(0, 10));
        o.put("resource_type", type);
        o.put("resource_name", name);
        o.put("required_version", version);
        o.put("source_url", sourceUrl);
        o.put("source_repository", repo);
        o.put("compatibility", "EXACT_OR_COMPATIBLE");
        return o;
    }

    @NonNull
    private static JSONObject makeTool(@NonNull String type, @NonNull String name, @NonNull String version) throws Exception {
        JSONObject o = new JSONObject();
        o.put("type", type);
        o.put("name", name);
        o.put("version", version);
        return o;
    }

    @NonNull
    public static JSONArray validateCompatibility(int requiredJava, @NonNull String gradleVersion,
                                                  @NonNull String gradleDistUrl, @NonNull String agpVersion,
                                                  int compileSdk, int targetSdk, int minSdk, boolean hasNdk) {
        JSONArray issues = new JSONArray();
        try {
            int minJdk = minJdkForAgp(agpVersion);
            if (requiredJava < minJdk) {
                issues.put(makeIssue("ERROR", "JDK_AGP_MISMATCH",
                    "AGP " + agpVersion + " requires JDK " + minJdk + "+, but project targets JDK " + requiredJava + "."));
            }
            String minGradle = minGradleForAgp(agpVersion);
            if (compareSemver(gradleVersion, minGradle) < 0) {
                issues.put(makeIssue("ERROR", "GRADLE_AGP_MISMATCH",
                    "AGP " + agpVersion + " requires Gradle " + minGradle + "+, but wrapper specifies Gradle " + gradleVersion + "."));
            }
            if (minSdk > targetSdk) {
                issues.put(makeIssue("ERROR", "SDK_RANGE_INVALID",
                    "minSdk (" + minSdk + ") cannot be greater than targetSdk (" + targetSdk + ")."));
            }
            if (targetSdk > compileSdk) {
                issues.put(makeIssue("WARNING", "TARGET_EXCEEDS_COMPILE",
                    "targetSdk (" + targetSdk + ") exceeds compileSdk (" + compileSdk + "). Recommended compileSdk >= targetSdk."));
            }
            if (!gradleDistUrl.isEmpty() && !GlobalResourceCacheManager.isTrustedDownloadUrl(gradleDistUrl)) {
                issues.put(makeIssue("ERROR", "UNTRUSTED_GRADLE_URL",
                    "Gradle distributionUrl is outside trusted official hosts: " + gradleDistUrl));
            }
            String arch = System.getProperty("os.arch", "aarch64");
            if (hasNdk && (arch.contains("aarch64") || arch.contains("arm64"))) {
                issues.put(makeIssue("INFO", "ARM64_NATIVE_NOTE",
                    "Native NDK/CMake detected on ARM64 host: using Termux ARM64 toolchain / cached NDK bridge."));
            }
        } catch (Exception ignored) {
        }
        return issues;
    }

    private static boolean hasBlockingCompatibilityError(@NonNull JSONArray issues) {
        for (int i = 0; i < issues.length(); i++) {
            JSONObject obj = issues.optJSONObject(i);
            if (obj != null && "ERROR".equals(obj.optString("severity"))) return true;
        }
        return false;
    }

    @NonNull
    private static JSONObject makeIssue(@NonNull String severity, @NonNull String code, @NonNull String message) throws Exception {
        JSONObject o = new JSONObject();
        o.put("severity", severity);
        o.put("code", code);
        o.put("message", message);
        return o;
    }

    @NonNull
    private static String detectFramework(@NonNull File projectDir, @NonNull String combinedGradle) {
        if (new File(projectDir, "pubspec.yaml").isFile()) return "flutter";
        if (new File(projectDir, "package.json").isFile() && readFileQuietly(new File(projectDir, "package.json")).contains("react-native")) {
            return "react_native";
        }
        if (combinedGradle.contains("androidx.compose") || combinedGradle.contains("compose = true") || combinedGradle.contains("compose true")) {
            return "jetpack_compose";
        }
        return "native_android";
    }

    @NonNull
    private static String resolveBuildPipeline(@NonNull String framework) {
        switch (framework) {
            case "flutter": return "flutter_gradle_pipeline";
            case "react_native": return "metro_gradle_pipeline";
            case "jetpack_compose": return "android_gradle_compose_pipeline";
            default: return "android_gradle_native_pipeline";
        }
    }

    @NonNull
    private static String detectAgpVersion(@NonNull String combinedGradle) {
        Matcher m1 = PAT_AGP_CLASSPATH.matcher(combinedGradle);
        if (m1.find()) return m1.group(1);
        Matcher m2 = PAT_AGP_PLUGIN.matcher(combinedGradle);
        if (m2.find() && m2.group(1) != null) return m2.group(1);
        Matcher m3 = PAT_TOML_AGP.matcher(combinedGradle);
        if (m3.find()) return m3.group(1);
        return "";
    }

    @NonNull
    private static String detectKotlinVersion(@NonNull String combinedGradle) {
        Matcher m1 = PAT_KOTLIN_PLUGIN.matcher(combinedGradle);
        if (m1.find()) return m1.group(1);
        Matcher m2 = PAT_TOML_KOTLIN.matcher(combinedGradle);
        if (m2.find()) return m2.group(1);
        return "";
    }

    private static int detectRequiredJavaVersion(@NonNull String combinedGradle, @NonNull String agpVersion, @NonNull String gradleVersion) {
        int declared = 0;
        Matcher m = PAT_JAVA_VER.matcher(combinedGradle);
        while (m.find()) {
            String raw = m.group(1) != null ? m.group(1) : (m.group(2) != null ? m.group(2) : m.group(3));
            if (raw != null) {
                raw = raw.replace("1_", "").replace("1.", "");
                try {
                    declared = Math.max(declared, Integer.parseInt(raw));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        int minForAgp = minJdkForAgp(agpVersion);
        int minForGradle = compareSemver(gradleVersion, "8.0") >= 0 ? 17 : 11;
        return Math.max(declared, Math.max(minForAgp, minForGradle));
    }

    public static int minJdkForAgp(@NonNull String agpVersion) {
        if (compareSemver(agpVersion, "8.0.0") >= 0) return 17;
        if (compareSemver(agpVersion, "7.0.0") >= 0) return 11;
        return 8;
    }

    @NonNull
    public static String minGradleForAgp(@NonNull String agpVersion) {
        if (compareSemver(agpVersion, "8.10.0") >= 0) return "8.11.1";
        if (compareSemver(agpVersion, "8.6.0") >= 0) return "8.7";
        if (compareSemver(agpVersion, "8.3.0") >= 0) return "8.4";
        if (compareSemver(agpVersion, "8.0.0") >= 0) return "8.0";
        return "7.5";
    }

    @NonNull
    private static String inferDefaultAgpForGradle(@NonNull String gradleVersion) {
        if (compareSemver(gradleVersion, "9.0") >= 0) return "8.13.2";
        if (compareSemver(gradleVersion, "8.7") >= 0) return "8.6.1";
        return "8.4.2";
    }

    @NonNull
    public static List<String> detectInstalledJdks() {
        Set<String> found = new LinkedHashSet<>();
        List<File> roots = Arrays.asList(
            new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "lib/jvm"),
            new File(TermuxConstants.TERMUX_HOME_DIR_PATH, "build-cache/jdk"),
            new File("/usr/lib/jvm")
        );
        for (File r : roots) {
            if (!r.isDirectory()) continue;
            File[] kids = r.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (!k.isDirectory()) continue;
                String n = k.getName().toLowerCase(Locale.US);
                if (n.contains("21")) found.add("21");
                else if (n.contains("17")) found.add("17");
                else if (n.contains("11")) found.add("11");
                else if (n.contains("8")) found.add("8");
            }
        }
        String envJava = System.getenv("JAVA_HOME");
        if (envJava != null && new File(envJava, "bin/java").exists()) {
            if (envJava.contains("21")) found.add("21");
            else if (envJava.contains("17")) found.add("17");
            else if (envJava.contains("11")) found.add("11");
        }
        return new ArrayList<>(found);
    }

    private static boolean isJdkInstalled(@NonNull List<String> installed, int required) {
        for (String v : installed) {
            try {
                if (Integer.parseInt(v) >= required) return true;
            } catch (NumberFormatException ignored) {
            }
        }
        return false;
    }

    @NonNull
    public static String resolveJavaHome(int requiredJava) {
        File[] candidates = new File[] {
            new File(TermuxConstants.TERMUX_HOME_DIR_PATH + "/build-cache/jdk/" + requiredJava),
            new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/lib/jvm/java-" + requiredJava + "-openjdk"),
            new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/lib/jvm/java-21-openjdk"),
            new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/lib/jvm/java-17-openjdk")
        };
        for (File c : candidates) {
            if (new File(c, "bin/java").exists()) return c.getAbsolutePath();
        }
        String env = System.getenv("JAVA_HOME");
        return env != null ? env : (TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/lib/jvm/java-" + requiredJava + "-openjdk");
    }

    @NonNull
    private static Set<String> detectRepositories(@NonNull String gradle) {
        Set<String> repos = new LinkedHashSet<>();
        if (gradle.contains("google()")) repos.add("https://dl.google.com/dl/android/maven2/");
        if (gradle.contains("mavenCentral()")) repos.add("https://repo1.maven.org/maven2/");
        if (gradle.contains("jitpack.io")) repos.add("https://jitpack.io");
        if (repos.isEmpty()) {
            repos.add("https://dl.google.com/dl/android/maven2/");
            repos.add("https://repo1.maven.org/maven2/");
        }
        return repos;
    }

    @NonNull
    private static Map<String, String> parseGradleProps(@NonNull String props) {
        Map<String, String> map = new LinkedHashMap<>();
        Matcher mi = PAT_PROP_INT.matcher(props);
        while (mi.find()) map.put(mi.group(1), mi.group(2));
        Matcher ms = PAT_PROP_STR.matcher(props);
        while (ms.find()) map.put(ms.group(1), ms.group(2));
        return map;
    }

    private static int parseSdkInt(@NonNull String text, @NonNull Pattern pat, int fallback) {
        Matcher m = pat.matcher(text);
        if (m.find() && m.group(1) != null) return parseIntOrDefault(m.group(1), fallback);
        return fallback;
    }

    @NonNull
    private static String detectPatternGroup(@NonNull String text, @NonNull Pattern pat) {
        Matcher m = pat.matcher(text);
        return m.find() && m.group(1) != null ? m.group(1).trim() : "";
    }

    private static int parseIntOrDefault(@Nullable String val, int def) {
        if (val == null || val.isEmpty()) return def;
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static int compareSemver(@NonNull String a, @NonNull String b) {
        String[] pa = a.replaceAll("[^0-9.]", "").split("\\.");
        String[] pb = b.replaceAll("[^0-9.]", "").split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = (i < pa.length && !pa[i].isEmpty()) ? parseIntOrDefault(pa[i], 0) : 0;
            int vb = (i < pb.length && !pb[i].isEmpty()) ? parseIntOrDefault(pb[i], 0) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static boolean hasNamedFile(@NonNull File root, @NonNull String targetName) {
        return walkCheck(root, targetName, null, 0);
    }

    private static boolean hasFilesWithExt(@NonNull File root, @NonNull String ext) {
        return walkCheck(root, null, ext, 0);
    }

    private static boolean walkCheck(@NonNull File dir, @Nullable String exactName, @Nullable String ext, int depth) {
        if (depth > 6 || !dir.isDirectory()) return false;
        File[] list = dir.listFiles();
        if (list == null) return false;
        for (File f : list) {
            String n = f.getName();
            if (f.isDirectory()) {
                if (n.equals(".git") || n.equals("build") || n.equals(".gradle")) continue;
                if (walkCheck(f, exactName, ext, depth + 1)) return true;
            } else {
                if (exactName != null && n.equals(exactName)) return true;
                if (ext != null && n.endsWith(ext)) return true;
            }
        }
        return false;
    }

    @NonNull
    private static String firstNonEmpty(@NonNull String a, @NonNull String b) {
        return !a.isEmpty() ? a : b;
    }

    @NonNull
    static String readFileQuietly(@NonNull File f) {
        if (!f.isFile()) return "";
        try (FileInputStream fis = new FileInputStream(f)) {
            int len = (int) Math.min(f.length(), 256 * 1024);
            byte[] buf = new byte[len];
            int total = 0;
            while (total < len) {
                int r = fis.read(buf, total, len - total);
                if (r <= 0) break;
                total += r;
            }
            return new String(buf, 0, total, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }
}
