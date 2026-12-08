idf_component_register(SRCS "main.c" "rv_frame.c" "rv_form.c"
                       INCLUDE_DIRS "."
                       REQUIRES esp_wifi esp_netif esp_event nvs_flash esp_http_server lwip esp_timer driver)
