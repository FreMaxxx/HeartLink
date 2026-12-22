# HeartLink

Серця гравця Minecraft (Paper 1.21+) на 3D-моделі з ESP8266 (ESP-12F).

```
Paper-плагін ──HTTPS POST /push──► relay (ваш сервер) ◄──WSS── ESP8266 (вдома у покупця)
```
ESP8266 підключається назовні, тому покупцю не треба налаштовувати роутер.

## 1. Relay (ваш сервер)
```
cd relay && npm install
node genkeys.js 100          # створює 100 ключів у keys.json і друкує їх (для наліпок/QR)
PORT=8080 node server.js     # за Caddy/nginx з TLS (wss://relay.example.com/ws)
npm test                     # локальні тести
```
Нові ключі в `keys.json` підхоплюються без перезапуску. Без файлу ключів можна запустити
для розробки: `ALLOW_ANY=1`.

Приклад Caddyfile: `relay.example.com { reverse_proxy localhost:8080 }`

## 2. Плагін
`mvn clean package` → `target/HeartLink-1.0.0.jar` у `plugins/`. У `config.yml` вкажіть `relay.url`.
Гравець вводить: `/heartlink link <ключ з коробки>`. Також `unlink`, `status`, `reload` (admin).
Прив'язки зберігаються у `plugins/HeartLink/links.yml`.

## 3. Прошивка ESP8266
Бібліотеки: WiFiManager, WebSockets, ArduinoJson v7, Adafruit NeoPixel.
У скетчі змініть `RELAY_HOST`. Плата: Generic ESP8266 / NodeMCU, Flash 4MB.
Перший запуск: точка `HeartLink-Setup` → вибрати Wi-Fi і ввести ключ. Скидання: FLASH 5 с при вмиканні.

Підключення: DIN стрічки WS2812B → GPIO4, 5V, GND спільний. Дані 3.3V на 5V-стрічку зазвичай
працюють, для надійності додайте level shifter (74AHCT125) або резистор 330 Ом.
Голий модуль ESP-12F потребує живлення 3.3V (не 5V), GPIO15 → GND, EN → 3.3V, GPIO0 → 3.3V при роботі.

## Індикація
червоний = повне серце, тьмяний = половина, золотий = поглинання; ≤3 серця пульсують;
синій = гравець не в грі; оранжевий = немає зв'язку з relay; бірюзовий = режим налаштування.

## Перед продажем
- перевірка сертифіката relay на ESP (зараз insecure), ліцензування/обфускація jar плагіна.
