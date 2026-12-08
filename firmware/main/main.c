/*
 * RuView-C3: experimental CSI + RSSI streamer for ESP32-C3.
 * Raw CSI only; all signal processing happens on the receiver.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "driver/gpio.h"
#include "esp_event.h"
#include "esp_http_server.h"
#include "esp_log.h"
#include "esp_mac.h"
#include "esp_netif.h"
#include "esp_random.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "esp_wifi.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "lwip/inet.h"
#include "lwip/sockets.h"
#include "nvs.h"
#include "nvs_flash.h"
#include "ping/ping_sock.h"

#include "rv_form.h"
#include "rv_frame.h"

#define FW_VERSION      "0.1.0-c3"
#define SUB_PORT        5006
#define SUB_TIMEOUT_US  (10 * 1000000LL)
#define PING_MS         50           /* 20 Hz traffic from the router */
#define AP_FALLBACK_S   30
#define BOOT_GPIO       GPIO_NUM_9
#define TX_POWER_QDBM   34           /* 8.5 dBm: many SuperMini antennas fail at full power */

static const char *TAG = "ruview-c3";

static struct {
    char ssid[33];
    char pass[65];
    char host[16];
    uint16_t port;
    uint8_t node;
} s_cfg = { .port = 5005, .node = 1 };

static char s_code[9];                      /* AP password and API token */
static QueueHandle_t s_queue;
static esp_ping_handle_t s_ping;
static SemaphoreHandle_t s_ping_lock;
static esp_timer_handle_t s_retry_timer;
static uint8_t s_bssid[6];
static volatile bool s_online;
static bool s_ap_on;
static char s_ip[16] = "0.0.0.0";
static volatile uint32_t s_csi_rx, s_csi_drop, s_udp_ok, s_udp_err;
static volatile int s_last_reason;

/* ---------- configuration ---------- */

static void nvs_str(nvs_handle_t h, const char *key, char *out, size_t len)
{
    size_t n = len;
    if (nvs_get_str(h, key, out, &n) != ESP_OK) out[0] = '\0';
}

static void config_load(void)
{
    nvs_handle_t h;
    if (nvs_open("rvcfg", NVS_READONLY, &h) != ESP_OK) return;
    nvs_str(h, "ssid", s_cfg.ssid, sizeof(s_cfg.ssid));
    nvs_str(h, "pass", s_cfg.pass, sizeof(s_cfg.pass));
    nvs_str(h, "host", s_cfg.host, sizeof(s_cfg.host));
    nvs_get_u16(h, "port", &s_cfg.port);
    nvs_get_u8(h, "node", &s_cfg.node);
    nvs_close(h);
}

static esp_err_t config_save(void)
{
    nvs_handle_t h;
    esp_err_t err = nvs_open("rvcfg", NVS_READWRITE, &h);
    if (err != ESP_OK) return err;
    if ((err = nvs_set_str(h, "ssid", s_cfg.ssid)) == ESP_OK &&
        (err = nvs_set_str(h, "pass", s_cfg.pass)) == ESP_OK &&
        (err = nvs_set_str(h, "host", s_cfg.host)) == ESP_OK &&
        (err = nvs_set_u16(h, "port", s_cfg.port)) == ESP_OK &&
        (err = nvs_set_u8(h, "node", s_cfg.node)) == ESP_OK) {
        err = nvs_commit(h);
    }
    nvs_close(h);
    return err;
}

static void code_load_or_create(void)      /* call after esp_wifi_start (true RNG) */
{
    nvs_handle_t h;
    ESP_ERROR_CHECK(nvs_open("rvid", NVS_READWRITE, &h));
    size_t n = sizeof(s_code);
    if (nvs_get_str(h, "code", s_code, &n) != ESP_OK) {
        snprintf(s_code, sizeof(s_code), "%08lu", (unsigned long)(esp_random() % 100000000UL));
        ESP_ERROR_CHECK(nvs_set_str(h, "code", s_code));
        ESP_ERROR_CHECK(nvs_commit(h));
    }
    nvs_close(h);
}

/* ---------- CSI ---------- */

/* Runs in the Wi-Fi task: copy and return, never block. */
static void csi_cb(void *ctx, wifi_csi_info_t *info)
{
    static rv_sample_t s;                  /* only the Wi-Fi task uses this */
    if (!info || !info->buf || !s_online || memcmp(info->mac, s_bssid, 6) != 0) return;
    if (info->len < 2 || info->len > RV_MAX_IQ) { s_csi_drop++; return; }
    s.rssi = info->rx_ctrl.rssi;
    s.noise_floor = info->rx_ctrl.noise_floor;
    s.channel = info->rx_ctrl.channel;
    s.first_word_invalid = info->first_word_invalid;
    s.len = info->len;
    memcpy(s.iq, info->buf, info->len);
    s_csi_rx++;
    if (xQueueSend(s_queue, &s, 0) != pdTRUE) s_csi_drop++;
}

static void csi_start(void)
{
    /* LLTF only: every frame has the same 64-subcarrier layout (128 bytes). */
    const wifi_csi_config_t cfg = {
        .lltf_en = true,
        .htltf_en = false,
        .stbc_htltf2_en = false,
        .ltf_merge_en = false,
        .channel_filter_en = false,
        .manu_scale = false,
    };
    ESP_ERROR_CHECK(esp_wifi_set_csi_config(&cfg));
    ESP_ERROR_CHECK(esp_wifi_set_csi_rx_cb(csi_cb, NULL));
    ESP_ERROR_CHECK(esp_wifi_set_csi(true));
}

/* ---------- traffic generator ---------- */

static void ping_stop_locked(void)
{
    if (s_ping) {
        esp_ping_stop(s_ping);
        esp_ping_delete_session(s_ping);
        s_ping = NULL;
    }
}

static void ping_stop(void)
{
    xSemaphoreTake(s_ping_lock, portMAX_DELAY);
    ping_stop_locked();
    xSemaphoreGive(s_ping_lock);
}

static void ping_start(uint32_t gateway)
{
    xSemaphoreTake(s_ping_lock, portMAX_DELAY);
    ping_stop_locked();
    esp_ping_config_t cfg = ESP_PING_DEFAULT_CONFIG();
    ip_addr_set_ip4_u32(&cfg.target_addr, gateway);
    cfg.count = ESP_PING_COUNT_INFINITE;
    cfg.interval_ms = PING_MS;
    cfg.data_size = 1;
    const esp_ping_callbacks_t cbs = { 0 };
    esp_err_t err = esp_ping_new_session(&cfg, &cbs, &s_ping);
    if (err == ESP_OK) err = esp_ping_start(s_ping);
    if (err != ESP_OK) ESP_LOGE(TAG, "ping: %s", esp_err_to_name(err));
    xSemaphoreGive(s_ping_lock);
}

/* ---------- Wi-Fi ---------- */

static void retry_cb(void *arg)
{
    if (!s_online && s_cfg.ssid[0]) esp_wifi_connect();
}

static void wifi_event(void *arg, esp_event_base_t base, int32_t id, void *data)
{
    if (base == WIFI_EVENT && id == WIFI_EVENT_STA_START) {
        if (s_cfg.ssid[0]) esp_wifi_connect();
    } else if (base == WIFI_EVENT && id == WIFI_EVENT_STA_CONNECTED) {
        const wifi_event_sta_connected_t *e = data;
        memcpy(s_bssid, e->bssid, 6);
    } else if (base == WIFI_EVENT && id == WIFI_EVENT_STA_DISCONNECTED) {
        const wifi_event_sta_disconnected_t *e = data;
        s_last_reason = e->reason;
        s_online = false;
        strcpy(s_ip, "0.0.0.0");
        ping_stop();
        ESP_LOGW(TAG, "disconnected, reason %d", e->reason);
        esp_timer_stop(s_retry_timer);     /* error if not running: harmless */
        esp_timer_start_once(s_retry_timer, (s_ap_on ? 10 : 2) * 1000000ULL);
    } else if (base == IP_EVENT && id == IP_EVENT_STA_GOT_IP) {
        const ip_event_got_ip_t *e = data;
        snprintf(s_ip, sizeof(s_ip), IPSTR, IP2STR(&e->ip_info.ip));
        s_online = true;
        ESP_LOGI(TAG, "online, IP %s", s_ip);
        ping_start(e->ip_info.gw.addr);
    }
}

static void ap_set(bool on)
{
    if (on == s_ap_on) return;
    esp_err_t err = esp_wifi_set_mode(on ? WIFI_MODE_APSTA : WIFI_MODE_STA);
    if (err == ESP_OK && on) {
        wifi_config_t ap = { 0 };
        uint8_t mac[6];
        esp_read_mac(mac, ESP_MAC_WIFI_SOFTAP);
        snprintf((char *)ap.ap.ssid, sizeof(ap.ap.ssid), "RuView-C3-%02X%02X", mac[4], mac[5]);
        memcpy(ap.ap.password, s_code, 8);
        ap.ap.authmode = WIFI_AUTH_WPA2_PSK;
        ap.ap.max_connection = 2;
        ap.ap.channel = 1;
        err = esp_wifi_set_config(WIFI_IF_AP, &ap);
    }
    if (err != ESP_OK) { ESP_LOGE(TAG, "AP: %s", esp_err_to_name(err)); return; }
    s_ap_on = on;
}

static void wifi_start(void)
{
    ESP_ERROR_CHECK(esp_netif_init());
    ESP_ERROR_CHECK(esp_event_loop_create_default());
    esp_netif_create_default_wifi_sta();
    esp_netif_create_default_wifi_ap();
    const wifi_init_config_t init = WIFI_INIT_CONFIG_DEFAULT();
    ESP_ERROR_CHECK(esp_wifi_init(&init));
    ESP_ERROR_CHECK(esp_event_handler_register(WIFI_EVENT, ESP_EVENT_ANY_ID, wifi_event, NULL));
    ESP_ERROR_CHECK(esp_event_handler_register(IP_EVENT, IP_EVENT_STA_GOT_IP, wifi_event, NULL));
    const esp_timer_create_args_t t = { .callback = retry_cb, .name = "retry" };
    ESP_ERROR_CHECK(esp_timer_create(&t, &s_retry_timer));

    ESP_ERROR_CHECK(esp_wifi_set_storage(WIFI_STORAGE_RAM));
    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_STA));
    wifi_config_t sta = { 0 };
    memcpy(sta.sta.ssid, s_cfg.ssid, strnlen(s_cfg.ssid, 32));
    memcpy(sta.sta.password, s_cfg.pass, strnlen(s_cfg.pass, 64));
    ESP_ERROR_CHECK(esp_wifi_set_config(WIFI_IF_STA, &sta));
    ESP_ERROR_CHECK(esp_wifi_start());
    ESP_ERROR_CHECK(esp_wifi_set_bandwidth(WIFI_IF_STA, WIFI_BW_HT20));
    ESP_ERROR_CHECK(esp_wifi_set_ps(WIFI_PS_NONE));     /* modem sleep starves CSI */
    ESP_ERROR_CHECK(esp_wifi_set_max_tx_power(TX_POWER_QDBM));
}

/* ---------- UDP ---------- */

static void udp_task(void *arg)
{
    static rv_sample_t s;
    static uint8_t frame[RV_HEADER_SIZE + RV_MAX_IQ];
    struct sockaddr_in sub = { 0 }, server = { 0 };
    int64_t sub_seen = 0;
    uint32_t seq = 0;

    server.sin_family = AF_INET;
    server.sin_port = htons(s_cfg.port);
    bool have_server = inet_pton(AF_INET, s_cfg.host, &server.sin_addr) == 1;

    int fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    struct sockaddr_in local = { .sin_family = AF_INET, .sin_port = htons(SUB_PORT) };
    if (fd < 0 || bind(fd, (struct sockaddr *)&local, sizeof(local)) != 0) {
        ESP_LOGE(TAG, "UDP socket failed, restarting");
        vTaskDelay(pdMS_TO_TICKS(5000));
        esp_restart();
    }

    for (;;) {
        bool got = xQueueReceive(s_queue, &s, pdMS_TO_TICKS(200)) == pdTRUE;

        /* The app subscribes with "RVSUB <code>" and renews every few seconds. */
        char msg[24];
        struct sockaddr_in from;
        socklen_t flen = sizeof(from);
        int n;
        while ((n = recvfrom(fd, msg, sizeof(msg) - 1, MSG_DONTWAIT,
                             (struct sockaddr *)&from, &flen)) > 0) {
            msg[n] = '\0';
            if (strncmp(msg, "RVSUB ", 6) == 0 && strcmp(msg + 6, s_code) == 0) {
                sub = from;
                sub_seen = esp_timer_get_time();
            }
            flen = sizeof(from);
        }

        if (!got) continue;
        size_t len = rv_frame_build(&s, s_cfg.node, seq++, frame, sizeof(frame));
        if (!len) continue;
        if (have_server) {
            if (sendto(fd, frame, len, 0, (struct sockaddr *)&server, sizeof(server)) == (int)len) s_udp_ok++;
            else s_udp_err++;
        }
        if (sub_seen && esp_timer_get_time() - sub_seen < SUB_TIMEOUT_US) {
            if (sendto(fd, frame, len, 0, (struct sockaddr *)&sub, sizeof(sub)) != (int)len) s_udp_err++;
        }
    }
}

/* ---------- HTTP API ---------- */

static void json_escape(const char *in, char *out, size_t len)
{
    size_t n = 0;
    for (; *in && n + 7 < len; in++) {
        unsigned char c = *in;
        if (c == '"' || c == '\\') { out[n++] = '\\'; out[n++] = c; }
        else if (c < 0x20) n += snprintf(out + n, len - n, "\\u%04x", c);
        else out[n++] = c;
    }
    out[n] = '\0';
}

static esp_err_t status_get(httpd_req_t *req)
{
    char ssid[200], json[768];
    int rssi = 0;
    if (!s_online || esp_wifi_sta_get_rssi(&rssi) != ESP_OK) rssi = 0;
    json_escape(s_cfg.ssid, ssid, sizeof(ssid));
    snprintf(json, sizeof(json),
             "{\"fw\":\"%s\",\"online\":%s,\"ssid\":\"%s\",\"ip\":\"%s\",\"rssi\":%d,"
             "\"host\":\"%s\",\"port\":%u,\"node\":%u,\"csi_rx\":%lu,\"csi_drop\":%lu,"
             "\"udp_ok\":%lu,\"udp_err\":%lu,\"heap\":%lu,\"min_heap\":%lu,"
             "\"uptime_s\":%lld,\"disc_reason\":%d}",
             FW_VERSION, s_online ? "true" : "false", ssid, s_ip, rssi,
             s_cfg.host, s_cfg.port, s_cfg.node,
             (unsigned long)s_csi_rx, (unsigned long)s_csi_drop,
             (unsigned long)s_udp_ok, (unsigned long)s_udp_err,
             (unsigned long)esp_get_free_heap_size(),
             (unsigned long)esp_get_minimum_free_heap_size(),
             esp_timer_get_time() / 1000000, s_last_reason);
    httpd_resp_set_type(req, "application/json");
    return httpd_resp_sendstr(req, json);
}

static esp_err_t config_post(httpd_req_t *req)
{
    char code[16] = "", body[512];
    if (httpd_req_get_hdr_value_str(req, "X-Auth", code, sizeof(code)) != ESP_OK ||
        strcmp(code, s_code) != 0) {
        vTaskDelay(pdMS_TO_TICKS(1000));   /* slows guessing */
        return httpd_resp_send_err(req, HTTPD_403_FORBIDDEN, "bad code");
    }
    if (req->content_len == 0 || req->content_len >= sizeof(body))
        return httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "bad length");
    size_t got = 0;
    while (got < req->content_len) {
        int n = httpd_req_recv(req, body + got, req->content_len - got);
        if (n <= 0) return ESP_FAIL;
        got += n;
    }
    body[got] = '\0';

    char ssid[33], pass[65], host[16], port[8], node[8];
    struct in_addr addr;
    if (!rv_form_get(body, "ssid", ssid, sizeof(ssid)) || !ssid[0] ||
        !rv_form_get(body, "pass", pass, sizeof(pass)) ||
        !rv_form_get(body, "host", host, sizeof(host)) ||
        (host[0] && inet_pton(AF_INET, host, &addr) != 1) ||
        !rv_form_get(body, "port", port, sizeof(port)) ||
        !rv_form_get(body, "node", node, sizeof(node)))
        return httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "bad field");
    long p = strtol(port, NULL, 10), id = strtol(node, NULL, 10);
    if (p < 1 || p > 65535 || id < 0 || id > 255)
        return httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "bad range");

    strcpy(s_cfg.ssid, ssid);
    strcpy(s_cfg.pass, pass);
    strcpy(s_cfg.host, host);
    s_cfg.port = p;
    s_cfg.node = id;
    if (config_save() != ESP_OK)
        return httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "save failed");
    httpd_resp_sendstr(req, "saved, restarting");
    vTaskDelay(pdMS_TO_TICKS(500));
    esp_restart();
    return ESP_OK;
}

static void http_start(void)
{
    httpd_handle_t server;
    httpd_config_t cfg = HTTPD_DEFAULT_CONFIG();
    cfg.stack_size = 6144;
    cfg.max_open_sockets = 3;
    cfg.lru_purge_enable = true;
    ESP_ERROR_CHECK(httpd_start(&server, &cfg));
    const httpd_uri_t get = { .uri = "/status", .method = HTTP_GET, .handler = status_get };
    const httpd_uri_t post = { .uri = "/config", .method = HTTP_POST, .handler = config_post };
    ESP_ERROR_CHECK(httpd_register_uri_handler(server, &get));
    ESP_ERROR_CHECK(httpd_register_uri_handler(server, &post));
}

/* ---------- main ---------- */

void app_main(void)
{
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase());
        err = nvs_flash_init();
    }
    ESP_ERROR_CHECK(err);
    config_load();

    s_queue = xQueueCreate(6, sizeof(rv_sample_t));
    s_ping_lock = xSemaphoreCreateMutex();
    if (!s_queue || !s_ping_lock) abort();

    wifi_start();
    code_load_or_create();
    if (!s_cfg.ssid[0]) ap_set(true);
    csi_start();
    http_start();
    if (xTaskCreate(udp_task, "udp", 4096, NULL, 5, NULL) != pdPASS) abort();

    const gpio_config_t btn = {
        .pin_bit_mask = 1ULL << BOOT_GPIO,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
    };
    ESP_ERROR_CHECK(gpio_config(&btn));

    int held = 0, offline = 0, tick = 0, stalled = 0;
    uint32_t last_rx = 0;
    for (;;) {
        vTaskDelay(pdMS_TO_TICKS(100));
        held = gpio_get_level(BOOT_GPIO) == 0 ? held + 1 : 0;
        if (held >= 30) {                  /* BOOT held 3 s while running */
            nvs_handle_t h;
            if (nvs_open("rvcfg", NVS_READWRITE, &h) == ESP_OK) {
                nvs_erase_all(h);
                nvs_commit(h);
                nvs_close(h);
            }
            esp_restart();
        }
        if (++tick % 10) continue;         /* once per second below */

        offline = s_online ? 0 : offline + 1;
        if (offline >= AP_FALLBACK_S) ap_set(true);
        if (s_online) ap_set(false);

        stalled = (s_online && s_csi_rx == last_rx) ? stalled + 1 : 0;
        last_rx = s_csi_rx;
        if (stalled >= 15) {               /* no CSI for 15 s: restart traffic */
            esp_netif_ip_info_t ip;
            esp_netif_t *sta = esp_netif_get_handle_from_ifkey("WIFI_STA_DEF");
            if (sta && esp_netif_get_ip_info(sta, &ip) == ESP_OK) ping_start(ip.gw.addr);
            stalled = 0;
        }
        if (tick % 100 == 0) {
            ESP_LOGI(TAG, "code=%s ip=%s csi=%lu drop=%lu", s_code, s_ip,
                     (unsigned long)s_csi_rx, (unsigned long)s_csi_drop);
        }
    }
}
