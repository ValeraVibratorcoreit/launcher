# HTTP-обновления Haval Launcher

Лаунчер обращается к `http://82.23.248.229/launcher/latest.json`.
Без опубликованной версии API отвечает 204. После публикации API возвращает
`versionCode`, `versionName`, `size` и `sha256`. APK доступен по
`/launcher/apk/<sha256>.apk`. Клиент проверяет размер, SHA-256, имя пакета,
версию и сертификат уже установленного приложения перед передачей APK Android.

## Сборка и публикация

Соберите APK в ветке `release` через `./build.sh --release`. Перед сборкой
задайте `VERSION_CODE` (больше предыдущего), `VERSION_NAME`,
`RELEASE_KEYSTORE`, `RELEASE_KEY_ALIAS`, `RELEASE_STORE_PASSWORD` и
`RELEASE_KEY_PASSWORD`. Для устройств с уже установленным лаунчером
используйте его текущий ключ подписи. Новый ключ подойдёт для чистой установки.

Из корня репозитория, с Python 3.11+, JDK 17 в PATH и Android SDK:

```bash
python3 server/publish.py out/launcher-signed.apk server/releases \
  --build-tools "$ANDROID_SDK_ROOT/build-tools/35.0.0"
```

Перенесите каталог `server/` на сервер вместе с `releases/`. При последующих
публикациях сначала переносите новый APK в `releases/apk/`, затем заменяйте
`latest.json` атомарным переименованием. Сохраните предыдущие APK для клиентов,
которые уже получили их метаданные. Закрытый ключ остаётся на машине сборки.

```bash
cd server
mkdir -p releases
docker compose up -d --build
curl -i http://127.0.0.1:8080/launcher/latest.json
```

В существующем HTTP-блоке nginx для IP настройте маршрут:

```nginx
location ^~ /launcher/ {
    proxy_pass http://127.0.0.1:8080;
}

location / {
    return 301 https://$host$request_uri;
}
```

Если редирект сейчас объявлен на уровне `server`, перенесите его в
`location /`. Маршрут `/launcher/` должен отдавать 200 или 204 по HTTP,
поскольку лаунчер запрещает редиректы для этого канала. Проверьте конфигурацию
через `nginx -t`, перечитайте её и проверьте публичный URL через `curl -i`.
