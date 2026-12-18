package com.termux.app.apkbuilder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI Android App Generator & Real Build Error Diagnostics Engine.
 */
public final class AiAppAssistantEngine {

    private static final Pattern PAT_KT_ERR = Pattern.compile("^e:\\s+(?:file://)?(.+?):(\\d+):(\\d+)\\s+(.+)$");
    private static final Pattern PAT_JAVA_ERR = Pattern.compile("^(/[^:]+\\.java):(\\d+):\\s+error:\\s+(.+)$");
    private static final Pattern PAT_XML_ERR = Pattern.compile("^(?:ERROR:)?\\s*(/[^:]+\\.xml):(\\d+)(?::\\d+)?:\\s*(.+)$");

    private final ProjectManagerAndScaffolder mProjectManager;
    private final GlobalResourceCacheManager mCacheManager;

    public AiAppAssistantEngine(@NonNull ProjectManagerAndScaffolder projectManager,
                                @NonNull GlobalResourceCacheManager cacheManager) {
        this.mProjectManager = projectManager;
        this.mCacheManager = cacheManager;
    }

    @NonNull
    public JSONObject generateAppFromPrompt(@NonNull String ownerId, @NonNull String prompt,
                                            @Nullable String preferredLanguage,
                                            @Nullable String apiKey, @Nullable String apiModel) throws Exception {
        String lower = prompt.toLowerCase(Locale.US);
        String appName = deriveAppName(prompt);
        String lang = (preferredLanguage != null && !preferredLanguage.isEmpty())
            ? preferredLanguage : (lower.contains("java") ? "java" : "kotlin");
        String ui = lower.contains("compose") ? "compose" : "xml";
        String templateId = lower.contains("webview") ? "webview_hybrid"
            : (lower.contains("dashboard") || lower.contains("analytics") || lower.contains("shop") ? "material_dashboard"
            : (ui.equals("compose") ? "kotlin_compose" : "kotlin_xml"));

        JSONObject project = mProjectManager.createProject(ownerId, appName, null, lang, ui, templateId, null);
        File projectDir = new File(project.optString("source_location"));
        String pkg = project.optString("package_name");

        JSONObject schema = synthesizeVisualSchemaFromPrompt(appName, prompt);
        String aiNotes = "Generated real Android project structure, XML layouts, and " + lang.toUpperCase(Locale.US)
            + " Activities. No APK has been compiled yet — inspect the detected build requirements below and click Build APK.";

        if (apiKey != null && !apiKey.trim().isEmpty()) {
            String remoteNote = tryOptionalGeminiSummary(prompt, apiKey.trim(),
                apiModel != null && !apiModel.isEmpty() ? apiModel : "gemini-2.5-flash");
            if (remoteNote != null && !remoteNote.isEmpty()) aiNotes = remoteNote;
        }

        JSONObject genResult = mProjectManager.saveVisualSchemaAndGenerate(projectDir, pkg, lang, schema, true);
        JSONObject manifest = BuildRequirementDetector.analyzeProject(
            project.optString("id"), projectDir, "debug", "apk", mCacheManager
        );

        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("project", project);
        out.put("generated_files", genResult.optJSONArray("generated_files"));
        out.put("requirements_manifest", manifest);
        out.put("build_completed", false);
        out.put("notes", aiNotes);
        return out;
    }

    @NonNull
    public JSONObject diagnoseBuildLog(@Nullable String buildLog) throws Exception {
        JSONArray diagnostics = new JSONArray();
        if (buildLog != null && !buildLog.trim().isEmpty()) {
            for (String raw : buildLog.split("\n")) {
                if (diagnostics.length() >= 25) break;
                String line = raw.trim();
                if (line.isEmpty()) continue;

                Matcher km = PAT_KT_ERR.matcher(line);
                if (km.matches()) {
                    diagnostics.put(makeDiag("kotlin", km.group(1), km.group(2), km.group(4), suggestFixForMessage(km.group(4))));
                    continue;
                }
                Matcher jm = PAT_JAVA_ERR.matcher(line);
                if (jm.matches()) {
                    diagnostics.put(makeDiag("java", jm.group(1), jm.group(2), jm.group(3), suggestFixForMessage(jm.group(3))));
                    continue;
                }
                Matcher xm = PAT_XML_ERR.matcher(line);
                if (xm.matches() && line.toLowerCase(Locale.US).contains("error")) {
                    diagnostics.put(makeDiag("xml", xm.group(1), xm.group(2), xm.group(3), suggestFixForMessage(xm.group(3))));
                    continue;
                }
                if (line.contains("Could not resolve") || line.contains("Execution failed for task")
                        || line.contains("Unsupported class file major version") || line.contains("AAPT")) {
                    diagnostics.put(makeDiag("gradle", "", "0", line, suggestFixForMessage(line)));
                }
            }
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("error_count", diagnostics.length());
        out.put("diagnostics", diagnostics);
        out.put("summary", diagnostics.length() == 0
            ? "No compiler error signatures detected in the supplied log."
            : "Detected " + diagnostics.length() + " actionable compiler/Gradle issue(s).");
        return out;
    }

    @NonNull
    private static String suggestFixForMessage(@NonNull String msg) {
        String l = msg.toLowerCase(Locale.US);
        if (l.contains("unresolved reference") || l.contains("cannot find symbol")) {
            return "Add the missing import or check the Gradle dependency in app/build.gradle and sync requirements.";
        }
        if (l.contains("unsupported class file major version") || l.contains("requires java")) {
            return "Update the project's required JDK version (JDK 17 or 21) in Project Configuration and re-run Build Preparation.";
        }
        if (l.contains("could not resolve")) {
            return "Disable offline mode so the Resource Manager can download and cache missing Maven/Google Maven artifacts.";
        }
        if (l.contains("aapt") || l.contains("resource") || l.contains("xml")) {
            return "Inspect the XML layout attribute/ID syntax and ensure referenced @string or @drawable resources exist.";
        }
        if (l.contains("keystore") || l.contains("sign")) {
            return "Configure or generate a valid release keystore in APK Exports -> Signing Manager.";
        }
        return "Inspect the referenced file and line in the Code Editor, apply the fix, and re-run the build pipeline.";
    }

    @NonNull
    private static JSONObject makeDiag(String kind, String file, String line, String msg, String fix) throws Exception {
        JSONObject o = new JSONObject();
        o.put("kind", kind);
        o.put("file", file != null ? file : "");
        o.put("line", line != null ? line : "0");
        o.put("message", msg != null ? msg : "");
        o.put("suggested_fix", fix);
        return o;
    }

    @NonNull
    private static JSONObject synthesizeVisualSchemaFromPrompt(@NonNull String appName, @NonNull String prompt) throws Exception {
        String lower = prompt.toLowerCase(Locale.US);
        JSONArray comps = new JSONArray();
        comps.put(comp("toolbar_top", "Toolbar", appName));

        if (lower.contains("login") || lower.contains("auth") || lower.contains("account")) {
            comps.put(comp("card_header", "Card", "Sign in to " + appName));
            comps.put(comp("input_email", "TextInput", "Email address"));
            comps.put(comp("input_password", "PasswordField", "Password"));
            comps.put(comp("chk_remember", "Checkbox", "Keep me signed in"));
            comps.put(comp("btn_login", "Button", "Sign In"));
        } else if (lower.contains("shop") || lower.contains("store") || lower.contains("commerce") || lower.contains("cart")) {
            comps.put(comp("input_search", "TextInput", "Search products..."));
            comps.put(comp("tabs_cat", "Tabs", "Featured | Popular | Deals"));
            comps.put(comp("card_featured", "Card", "Featured Deal — 25% Off Today"));
            comps.put(comp("list_products", "List", "Product Catalog"));
            comps.put(comp("btn_checkout", "Button", "View Cart & Checkout"));
            comps.put(comp("nav_bottom", "NavigationBar", "Home | Catalog | Cart | Profile"));
        } else if (lower.contains("task") || lower.contains("todo") || lower.contains("note")) {
            comps.put(comp("input_task", "TextInput", "Add a new task or note..."));
            comps.put(comp("btn_add_task", "Button", "Add Item"));
            comps.put(comp("chk_item1", "Checkbox", "Review build requirements"));
            comps.put(comp("list_tasks", "List", "Active Tasks"));
        } else if (lower.contains("web") || lower.contains("browser") || lower.contains("portal")) {
            comps.put(comp("input_url", "TextInput", "https://example.com"));
            comps.put(comp("progress_load", "ProgressIndicator", "100"));
            comps.put(comp("webview_content", "WebView", "https://developer.android.com"));
        } else {
            comps.put(comp("card_welcome", "Card", appName + " — Smart Mobile Workspace"));
            comps.put(comp("txt_desc", "Text", prompt.length() > 140 ? prompt.substring(0, 140) + "..." : prompt));
            comps.put(comp("switch_mode", "Switch", "Enable Smart Sync"));
            comps.put(comp("progress_status", "ProgressIndicator", "80"));
            comps.put(comp("btn_action", "Button", "Run Primary Action"));
            comps.put(comp("nav_main", "NavigationBar", "Home | Explore | Settings"));
        }

        JSONObject mainScreen = new JSONObject();
        mainScreen.put("id", "screen_main");
        mainScreen.put("name", "MainActivity");
        mainScreen.put("layout_file", "activity_main.xml");
        mainScreen.put("components", comps);

        JSONObject schema = new JSONObject();
        schema.put("version", 1);
        schema.put("screens", new JSONArray().put(mainScreen));
        return schema;
    }

    @NonNull
    private static JSONObject comp(String id, String type, String text) throws Exception {
        JSONObject c = new JSONObject();
        c.put("id", id);
        c.put("type", type);
        c.put("text", text);
        c.put("width", "match_parent");
        c.put("height", "wrap_content");
        c.put("padding", 12);
        c.put("marginBottom", 10);
        return c;
    }

    @NonNull
    private static String deriveAppName(@NonNull String prompt) {
        String cleaned = prompt.replaceAll("(?i)\\b(build|create|make|generate|an?|android|app|application|for|me|with|that)\\b", " ")
            .replaceAll("[^A-Za-z0-9 ]", " ").trim();
        String[] words = cleaned.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(3, words.length); i++) {
            if (words[i].isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(words[i].charAt(0)))
              .append(words[i].length() > 1 ? words[i].substring(1).toLowerCase(Locale.US) : "");
        }
        return sb.length() > 0 ? sb.toString() : "Smart Android App";
    }

    @Nullable
    private static String tryOptionalGeminiSummary(@NonNull String prompt, @NonNull String apiKey, @NonNull String model) {
        try {
            String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + apiKey;
            HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(20_000);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            JSONObject body = new JSONObject();
            JSONObject part = new JSONObject().put("text",
                "Give a concise 2-sentence architecture summary for an Android app based on: " + prompt);
            body.put("contents", new JSONArray().put(new JSONObject().put("parts", new JSONArray().put(part))));

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                StringBuilder resp = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) resp.append(line);
                }
                JSONObject json = new JSONObject(resp.toString());
                JSONArray cands = json.optJSONArray("candidates");
                if (cands != null && cands.length() > 0) {
                    return cands.getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).optString("text", "");
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
