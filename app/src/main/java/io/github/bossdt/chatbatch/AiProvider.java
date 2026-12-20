package io.github.bossdt.chatbatch;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;

final class AiProvider {
    static final int MAX_HISTORY_TURNS = 24;
    static final int MAX_TURN_CHARS = 3000;
    static final int MAX_HISTORY_CHARS = 12000;

    private static final String STORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "io.github.bossdt.chatbatch.ai.credentials.v1";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final String ENDPOINT = "/chat/completions";
    private static final int MAX_REQUEST_BYTES = 256 * 1024;
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final int MAX_REPLY_LENGTH = 4_000;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 35_000;
    private static final int RESPONSE_LIMIT_MS = 50_000;
    private static final int MAX_PROFILES = 25;
    private static final int MIGRATION_MAX_CHARS = 330_000;
    private static final int MIGRATION_VERSION = 1;
    private static final Object PROFILE_LOCK = new Object();
    private static final String PROFILE_IDS = "provider_profile_ids";
    private static final String ACTIVE_PROFILE = "provider_active_profile";
    private static final String LEGACY_PROFILE = "legacy";
    private static final String AUTOMATIC_ALLOWED = "automatic_reply_allowed";
    private static final String ALL_AUTOMATIC_ALLOWED = "all_automatic_reply_allowed";
    private static final String[] PROFILE_FIELDS = {
            "vendor", "base_url", "model", "sealed_api_key", "rules", "role", "limits"
    };

    private final SharedPreferences preferences;

    AiProvider(Context context) {
        preferences = context.getSharedPreferences("bossdt_ai_config_v1", Context.MODE_PRIVATE);
    }

    boolean automaticAllowed() {
        return preferences.getBoolean(AUTOMATIC_ALLOWED, false);
    }

    boolean allAutomaticAllowed() {
        Map<String, ?> saved = preferences.getAll();
        return Boolean.TRUE.equals(saved.get(AUTOMATIC_ALLOWED))
                && Boolean.TRUE.equals(saved.get(ALL_AUTOMATIC_ALLOWED));
    }

    void setAutomaticAllowed(boolean allowed) {
        synchronized (PROFILE_LOCK) {
            commit(writeAutomaticPreference(preferences.edit(), allowed));
        }
    }

    void setAllAutomaticAllowed(boolean allowed) {
        synchronized (PROFILE_LOCK) {
            if (allowed && !automaticAllowed()) {
                throw new ConfigurationError("请先开启允许自动回复");
            }
            commit(preferences.edit().putBoolean(ALL_AUTOMATIC_ALLOWED, allowed));
        }
    }

    private static SharedPreferences.Editor writeAutomaticPreference(SharedPreferences.Editor edit,
            boolean allowed) {
        edit.putBoolean(AUTOMATIC_ALLOWED, allowed);
        if (!allowed) edit.remove(ALL_AUTOMATIC_ALLOWED);
        return edit;
    }

    Config load() {
        Map<String, ?> saved = preferences.getAll();
        return readProfile(saved, active(saved, profileIds(saved)));
    }

    void save(Config config, boolean automaticAllowed) {
        synchronized (PROFILE_LOCK) {
            Map<String, ?> saved = preferences.getAll();
            List<String> ids = profileIds(saved);
            saveProfile(saved, ids, active(saved, ids), config, automaticAllowed);
        }
    }

    List<Profile> profiles() {
        Map<String, ?> saved = preferences.getAll();
        List<Profile> profiles = new ArrayList<>();
        for (String id : profileIds(saved)) {
            String prefix = storedPrefix(saved, id);
            profiles.add(new Profile(id, field(saved, prefix + "vendor"),
                    field(saved, prefix + "base_url"), field(saved, prefix + "model")));
        }
        return Collections.unmodifiableList(profiles);
    }

    String activeProfileId() {
        Map<String, ?> saved = preferences.getAll();
        return active(saved, profileIds(saved));
    }

    Config load(String id) {
        Map<String, ?> saved = preferences.getAll();
        if (id == null || id.isEmpty()) return readProfile(saved, "");
        requireProfile(profileIds(saved), id);
        return readProfile(saved, id);
    }

    void save(String id, Config config, boolean automaticAllowed) {
        synchronized (PROFILE_LOCK) {
            Map<String, ?> saved = preferences.getAll();
            saveProfile(saved, profileIds(saved), id, config, automaticAllowed);
        }
    }

    void selectProfile(String id) {
        synchronized (PROFILE_LOCK) {
            Map<String, ?> saved = preferences.getAll();
            List<String> ids = profileIds(saved);
            requireProfile(ids, id);
            SharedPreferences.Editor edit = preferences.edit();
            migrateLegacy(saved, edit);
            commit(edit.putString(PROFILE_IDS, new JSONArray(ids).toString())
                    .putString(ACTIVE_PROFILE, id));
        }
    }

    Bundle exportForMigration() {
        Map<String, ?> saved = preferences.getAll();
        List<String> ids = profileIds(saved);
        Bundle data = new Bundle();
        int characters = 0;
        for (String id : ids) {
            Config config = readProfile(saved, id);
            config.validate();
            characters = countMigrationCharacters(characters, config);
            Bundle profile = new Bundle();
            profile.putString("vendor", config.vendor);
            profile.putString("base_url", config.baseUrl);
            profile.putString("model", config.model);
            profile.putString("api_key", config.apiKey);
            profile.putString("rules", config.rules);
            profile.putString("role", config.role);
            profile.putString("limits", config.limits);
            data.putBundle(id, profile);
        }
        Bundle export = new Bundle();
        export.putInt("version", MIGRATION_VERSION);
        export.putStringArrayList(PROFILE_IDS, new ArrayList<>(ids));
        export.putString(ACTIVE_PROFILE, active(saved, ids));
        export.putBoolean(AUTOMATIC_ALLOWED, Boolean.TRUE.equals(saved.get(AUTOMATIC_ALLOWED)));
        export.putBundle("profiles", data);
        return export;
    }

    void importFromMigration(Bundle payload) {
        synchronized (PROFILE_LOCK) {
            if (!profileIds(preferences.getAll()).isEmpty()) return;
            if (payload == null || payload.getInt("version") != MIGRATION_VERSION) {
                throw new ConfigurationError("无法读取旧版厂商配置");
            }
            ArrayList<String> ids = payload.getStringArrayList(PROFILE_IDS);
            Bundle data = payload.getBundle("profiles");
            String activeId = payload.getString(ACTIVE_PROFILE);
            if (ids == null || data == null || ids.size() > MAX_PROFILES
                    || data.size() != ids.size()
                    || (!ids.isEmpty() && !ids.contains(activeId))) {
                throw new ConfigurationError("旧版厂商配置格式无效");
            }
            if (ids.isEmpty()) return;
            SharedPreferences.Editor edit = preferences.edit();
            int characters = 0;
            for (String id : ids) {
                if (!validMigrationId(id)) {
                    throw new ConfigurationError("旧版厂商配置标识无效");
                }
                Bundle profile = data.getBundle(id);
                if (profile == null) throw new ConfigurationError("旧版厂商配置不完整");
                Config config = new Config(profile.getString("vendor"), profile.getString("base_url"),
                        profile.getString("model"), profile.getString("api_key"),
                        profile.getString("rules"), profile.getString("role", Config.DEFAULT_ROLE),
                        profile.getString("limits", Config.DEFAULT_LIMITS));
                config.validate();
                characters = countMigrationCharacters(characters, config);
                writeProfile(edit, id, config, seal(config.apiKey));
            }
            commit(edit.putString(PROFILE_IDS, new JSONArray(ids).toString())
                    .putString(ACTIVE_PROFILE, activeId)
                    .putBoolean(AUTOMATIC_ALLOWED, payload.getBoolean(AUTOMATIC_ALLOWED))
                    .remove(ALL_AUTOMATIC_ALLOWED));
        }
    }

    private static boolean validMigrationId(String id) {
        if (LEGACY_PROFILE.equals(id)) return true;
        if (id == null || id.length() != 36) return false;
        try {
            return UUID.fromString(id).toString().equals(id);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static int countMigrationCharacters(int previous, Config config) {
        int count = previous;
        for (String field : new String[]{config.vendor, config.baseUrl, config.model,
                config.apiKey, config.rules, config.role, config.limits}) {
            if (field.length() > MIGRATION_MAX_CHARS - count) {
                throw new ConfigurationError("旧版厂商配置太大，无法迁移");
            }
            count += field.length();
        }
        return count;
    }

    private void saveProfile(Map<String, ?> saved, List<String> ids, String id, Config config,
            boolean automaticAllowed) {
        config.validate();
        if (id == null || id.isEmpty()) {
            if (ids.size() >= MAX_PROFILES) {
                throw new ConfigurationError("最多保存 " + MAX_PROFILES + " 套厂商配置");
            }
            id = UUID.randomUUID().toString();
            ids.add(id);
        } else {
            requireProfile(ids, id);
        }
        String encryptedKey = seal(config.apiKey);
        SharedPreferences.Editor edit = preferences.edit();
        migrateLegacy(saved, edit);
        writeProfile(edit, id, config, encryptedKey);
        edit.putString(PROFILE_IDS, new JSONArray(ids).toString()).putString(ACTIVE_PROFILE, id);
        commit(writeAutomaticPreference(edit, automaticAllowed));
    }

    private static void writeProfile(SharedPreferences.Editor edit, String id,
            Config config, String encryptedKey) {
        String prefix = prefix(id);
        edit.putString(prefix + "vendor", config.vendor)
                .putString(prefix + "base_url", config.baseUrl)
                .putString(prefix + "model", config.model)
                .putString(prefix + "sealed_api_key", encryptedKey)
                .putString(prefix + "rules", config.rules)
                .putString(prefix + "role", config.role)
                .putString(prefix + "limits", config.limits);
    }

    private static void commit(SharedPreferences.Editor edit) {
        if (!edit.commit()) throw new ConfigurationError("无法保存 AI 配置");
    }

    private static Config readProfile(Map<String, ?> saved, String id) {
        if (id.isEmpty()) return Config.blank();
        String prefix = storedPrefix(saved, id);
        return new Config(field(saved, prefix + "vendor"), field(saved, prefix + "base_url"),
                field(saved, prefix + "model"), unseal(field(saved, prefix + "sealed_api_key")),
                field(saved, prefix + "rules", Config.DEFAULT_RULES),
                field(saved, prefix + "role", Config.DEFAULT_ROLE),
                field(saved, prefix + "limits", Config.DEFAULT_LIMITS));
    }

    private static List<String> profileIds(Map<String, ?> saved) {
        List<String> ids = new ArrayList<>();
        if (!saved.containsKey(PROFILE_IDS)) {
            if (hasLegacyProfile(saved)) ids.add(LEGACY_PROFILE);
            return ids;
        }
        try {
            JSONArray index = new JSONArray(field(saved, PROFILE_IDS));
            for (int i = 0; i < index.length() && ids.size() < MAX_PROFILES; i++) {
                String id = index.getString(i);
                if (!id.isEmpty() && !ids.contains(id) && saved.containsKey(prefix(id) + "model")) {
                    ids.add(id);
                }
            }
        } catch (JSONException e) {
            throw new ConfigurationError("无法读取已保存的厂商配置");
        }
        return ids;
    }

    private static String active(Map<String, ?> saved, List<String> ids) {
        String id = field(saved, ACTIVE_PROFILE);
        if (ids.contains(id)) return id;
        return ids.isEmpty() ? "" : ids.get(0);
    }

    private static void requireProfile(List<String> ids, String id) {
        if (!ids.contains(id)) throw new ConfigurationError("该厂商配置已不存在");
    }

    private static String prefix(String id) {
        return "provider." + id + ".";
    }

    private static String storedPrefix(Map<String, ?> saved, String id) {
        return LEGACY_PROFILE.equals(id) && !saved.containsKey(PROFILE_IDS) ? "" : prefix(id);
    }

    private static boolean hasLegacyProfile(Map<String, ?> saved) {
        return !field(saved, "sealed_api_key").isEmpty();
    }

    private static void migrateLegacy(Map<String, ?> saved, SharedPreferences.Editor edit) {
        if (saved.containsKey(PROFILE_IDS) || !hasLegacyProfile(saved)) return;
        String prefix = prefix(LEGACY_PROFILE);
        for (String name : PROFILE_FIELDS) {
            if (saved.get(name) instanceof String) {
                edit.putString(prefix + name, field(saved, name)).remove(name);
            }
        }
    }

    private static String seal(String key) {
        try {
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(true));
            byte[] encrypted = cipher.doFinal(key.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "."
                    + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            throw new ConfigurationError("无法使用手机密钥库保存 API Key");
        }
    }

    static String complete(Config config, String prompt, String input) throws IOException {
        return complete(config, prompt, Collections.singletonList(new Turn("user", input)));
    }

    static String complete(Config config, String prompt, List<Turn> history) throws IOException {
        config.validate();
        byte[] payload = requestBody(config, prompt, validateHistory(history));
        long deadline = SystemClock.elapsedRealtime() + RESPONSE_LIMIT_MS;
        HttpsURLConnection connection = (HttpsURLConnection) new URL(
                config.endpoint().toASCIIString()).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + config.apiKey);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw httpError(status);
            return parseReply(readResponse(connection, deadline));
        } finally {
            connection.disconnect();
        }
    }

    static String errorMessage(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConfigurationError || cause instanceof ProviderError) {
                return cause.getMessage();
            }
            if (cause instanceof SocketTimeoutException) return "等待厂商响应超时，请稍后重试";
            if (cause instanceof UnknownHostException) return "无法解析厂商域名，请检查 API 地址";
            if (cause instanceof SSLException) return "无法建立安全连接，请检查厂商证书";
            if (cause instanceof NoRouteToHostException) return "手机网络无法到达厂商地址";
            if (cause instanceof ConnectException) return "无法连接厂商服务器，请检查手机网络和 API 地址";
            if (cause instanceof SocketException) return "与厂商的连接已中断，请稍后重试";
            if (cause == cause.getCause()) break;
        }
        return "连接 AI 厂商失败，请检查网络和配置";
    }

    private static String field(Map<String, ?> fields, String name) {
        return field(fields, name, "");
    }

    private static String field(Map<String, ?> fields, String name, String defaultValue) {
        Object value = fields.get(name);
        return value instanceof String ? (String) value : defaultValue;
    }

    private static String unseal(String sealed) {
        int separator = sealed.indexOf('.');
        if (separator <= 0 || separator == sealed.length() - 1) return "";
        try {
            SecretKey key = secretKey(false);
            if (key == null) return "";
            byte[] iv = Base64.decode(sealed.substring(0, separator), Base64.NO_WRAP);
            byte[] encrypted = Base64.decode(sealed.substring(separator + 1), Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            return "";
        }
    }

    private static synchronized SecretKey secretKey(boolean create)
            throws IOException, GeneralSecurityException {
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        Key key = store.getKey(KEY_ALIAS, null);
        if (key instanceof SecretKey) return (SecretKey) key;
        if (!create) return null;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }

    private static List<Turn> validateHistory(List<Turn> history) {
        if (history == null || history.isEmpty()) {
            throw new ConfigurationError("请输入要回复的内容");
        }
        if (history.size() > MAX_HISTORY_TURNS) {
            throw new ConfigurationError("对话历史轮数过多");
        }
        List<Turn> turns = new ArrayList<>(history.size());
        int total = 0;
        for (Turn turn : history) {
            if (turn == null || (!"user".equals(turn.role) && !"assistant".equals(turn.role))) {
                throw new ConfigurationError("对话历史中的消息角色无效");
            }
            if (turn.text == null || turn.text.trim().isEmpty()) {
                throw new ConfigurationError("对话中含有空消息");
            }
            if (turn.text.length() > MAX_TURN_CHARS) {
                throw new ConfigurationError("对话中的单条消息过长");
            }
            total += turn.text.length();
            if (total > MAX_HISTORY_CHARS) {
                throw new ConfigurationError("对话历史内容过长");
            }
            turns.add(turn);
        }
        if (!"user".equals(turns.get(turns.size() - 1).role)) {
            throw new ConfigurationError("最后一条消息必须来自对方");
        }
        return turns;
    }

    private static byte[] requestBody(Config config, String prompt, List<Turn> history)
            throws ProviderError {
        try {
            JSONArray messages = new JSONArray();
            if (prompt != null && !prompt.trim().isEmpty()) {
                messages.put(new JSONObject().put("role", "system").put("content", prompt));
            }
            for (Turn turn : history) {
                messages.put(new JSONObject().put("role", turn.role).put("content", turn.text));
            }
            JSONObject request = new JSONObject().put("model", config.model)
                    .put("stream", false)
                    .put("messages", messages);
            if ("deepseek-flash".equals(config.model)
                    && "api.deepseek.com".equalsIgnoreCase(config.endpoint().getHost())) {
                request.put("thinking", new JSONObject().put("type", "disabled"));
            }
            byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_REQUEST_BYTES) throw new ProviderError("发送内容过长");
            return bytes;
        } catch (JSONException e) {
            throw new ProviderError("无法生成请求");
        }
    }

    private static String readResponse(HttpsURLConnection connection, long deadline) throws IOException {
        if (connection.getContentLengthLong() > MAX_RESPONSE_BYTES) {
            throw new ProviderError("厂商返回内容过长");
        }
        try (InputStream input = connection.getInputStream();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int size; (size = input.read(buffer)) != -1; ) {
                if (SystemClock.elapsedRealtime() > deadline) {
                    throw new SocketTimeoutException();
                }
                if (size > MAX_RESPONSE_BYTES - output.size()) {
                    throw new ProviderError("厂商返回内容过长");
                }
                output.write(buffer, 0, size);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String parseReply(String body) throws ProviderError {
        final String reply;
        try {
            Object content = new JSONObject(body).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").get("content");
            if (!(content instanceof String)) throw new ProviderError("模型未返回文字回复");
            reply = ((String) content).trim();
        } catch (JSONException e) {
            throw new ProviderError("厂商返回格式与 Chat Completions 不兼容");
        }
        if (reply.isEmpty()) throw new ProviderError("模型未返回文字回复");
        if (reply.length() > MAX_REPLY_LENGTH) throw new ProviderError("模型回复过长，请缩短回复要求");
        return reply;
    }

    private static ProviderError httpError(int status) {
        String info;
        switch (status) {
            case 400:
            case 422:
                info = "厂商拒绝了请求参数，请检查模型和兼容性";
                break;
            case 401:
            case 403:
                info = "认证失败或无访问权限，请检查 API Key";
                break;
            case 402:
                info = "厂商账户余额不足，请检查账户";
                break;
            case 404:
                info = "找不到 API 接口或模型，请检查地址和模型名";
                break;
            case 429:
                info = "厂商限流或额度不足，请稍后重试";
                break;
            default:
                info = status >= 500 ? "厂商服务暂时不可用"
                        : status >= 300 && status < 400 ? "厂商要求跳转，请填写最终 API 地址"
                        : "厂商请求失败";
        }
        return new ProviderError(info + "（HTTP " + status + "）");
    }

    static final class Turn {
        final String role;
        final String text;

        Turn(String role, String text) {
            this.role = role;
            this.text = text;
        }
    }

    static final class Profile {
        final String id;
        final String vendor;
        final String baseUrl;
        final String model;

        private Profile(String id, String vendor, String baseUrl, String model) {
            this.id = id;
            this.vendor = vendor;
            this.baseUrl = baseUrl;
            this.model = model;
        }
    }

    static final class Config {
        static final String DEFAULT_ROLE =
                "你是求职者的沟通助手。根据求职者已提供的信息，用简短、自然、礼貌的中文回复招聘方。";
        static final String DEFAULT_RULES =
                "1. 回复控制在 1–3 句话，优先回答对方最新的问题。\n"
                + "2. 根据对话中已确认的信息回复。缺少到岗、薪资、地点或面试安排时，先询问确认。\n"
                + "3. 对岗位细节不明确的情况，可以询问职责、工作地点或后续沟通方式。";
        static final String DEFAULT_LIMITS =
                "1. 禁止编造学历、工作经历、联系方式或求职意向。\n"
                + "2. 禁止替求职者承诺薪资、入职或约定尚未确认的面试时间。\n"
                + "3. 禁止披露证件号码、详细地址等敏感信息，回复只使用纯文本。";

        final String vendor;
        final String baseUrl;
        final String model;
        final String apiKey;
        final String rules;
        final String role;
        final String limits;

        Config(String vendor, String baseUrl, String model, String apiKey, String rules) {
            this(vendor, baseUrl, model, apiKey, rules, DEFAULT_ROLE, DEFAULT_LIMITS);
        }

        static Config blank() {
            return new Config("", "", "", "", DEFAULT_RULES, DEFAULT_ROLE, DEFAULT_LIMITS);
        }

        Config(String vendor, String baseUrl, String model, String apiKey, String rules,
                String role, String limits) {
            this.vendor = clean(vendor);
            this.baseUrl = clean(baseUrl);
            this.model = clean(model);
            this.apiKey = clean(apiKey);
            this.rules = clean(rules);
            this.role = clean(role);
            this.limits = clean(limits);
        }

        void validate() {
            endpoint();
            if (model.isEmpty()) throw new ConfigurationError("请填写模型名");
            if (apiKey.isEmpty()) throw new ConfigurationError("请填写 API Key");
            for (int i = 0; i < apiKey.length(); i++) {
                char character = apiKey.charAt(i);
                if (character <= ' ' || character > '~') {
                    throw new ConfigurationError("API Key 含有无法用于认证的字符");
                }
            }
        }

        private URI endpoint() {
            try {
                URI uri = new URI(baseUrl);
                if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                        || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                        || uri.getRawFragment() != null || uri.getPort() > 65535) {
                    throw new ConfigurationError("请填写有效的 HTTPS API 地址");
                }
                String path = uri.getRawPath().replaceFirst("/+$", "");
                if (path.isEmpty()) path = "/v1";
                if (!path.endsWith(ENDPOINT)) path += ENDPOINT;
                return new URI("https://" + uri.getRawAuthority() + path);
            } catch (URISyntaxException e) {
                throw new ConfigurationError("请填写有效的 HTTPS API 地址");
            }
        }

        private static String clean(String value) {
            return value == null ? "" : value.trim();
        }
    }

    private static final class ConfigurationError extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        ConfigurationError(String message) {
            super(message);
        }
    }

    private static final class ProviderError extends IOException {
        private static final long serialVersionUID = 1L;

        ProviderError(String message) {
            super(message);
        }
    }
}
