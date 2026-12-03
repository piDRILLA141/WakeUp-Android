# Постоянная подпись APK

Обычный workflow **Android** собирает тестовый APK отладочным ключом GitHub runner.
Он не использует секреты подписи и не запрашивает подтверждение окружения. Для
постоянной подписи предназначен только **Persistent APK Signing**.

## Регистрация ручного workflow

GitHub принимает `workflow_dispatch` только если файл workflow есть в ветке по
умолчанию. Регистрация выполнена в [PR №1](https://github.com/piDRILLA141/WakeUp-Android/pull/1).
При обновлении workflow переносите в `main` только
`.github/workflows/persistent-apk-signing.yml` отдельным PR. Файл должен совпадать
с версией в рабочей ветке. Код Android-проекта находится в
`build/downloadable-debug-apk`, и оба задания выполняются только для запуска
на этой ветке в исходном репозитории.

## Секреты окружения

В репозитории откройте **Settings → Environments → release-signing**. Проверьте
обязательное подтверждение владельцем, ограничение на ветку
`build/downloadable-debug-apk` и запрет обхода защиты администраторами. Если
включён запрет подтверждать собственные запуски, запуск и одобрение нужно выполнить
разными уполномоченными аккаунтами в соответствии с настройками окружения.

В разделе **Environment secrets** нажмите **Add environment secret** для каждого
значения. Используйте секреты окружения `release-signing` и храните резервную
копию JKS отдельно.

| Имя | Значение |
| --- | --- |
| `PODYOM_KEYSTORE_BASE64` | Содержимое файла JKS в Base64 одной строкой. Base64 обратим, обращайтесь с ним как с ключом. |
| `PODYOM_KEYSTORE_PASSWORD` | Пароль хранилища JKS. |
| `PODYOM_KEY_ALIAS` | Псевдоним записи с постоянным ключом. |
| `PODYOM_KEY_PASSWORD` | Пароль ключевой записи, даже если он совпадает с паролем хранилища. |

Кодируйте JKS на своём компьютере. На macOS можно скопировать результат в буфер
без вывода в терминал.

```bash
base64 < "/путь/к/podyom.jks" | tr -d '\r\n' | pbcopy
```

В PowerShell на Windows это можно сделать так.

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes('C:\путь\к\podyom.jks')) | Set-Clipboard
```

Вставьте значение только в поле `PODYOM_KEYSTORE_BASE64` и очистите буфер.
GitHub принимает до 48 КБ на один секрет. Ключ, Base64 и пароли не передавайте
в чат, PR, issue, репозиторные секреты или workflow inputs.

## Запуск и проверка

1. Получите публичный SHA-256 своего сертификата локально командой
   `keytool -list -v -keystore "/путь/к/podyom.jks" -alias "имя_записи"`.
   Введите пароль в интерактивном запросе `keytool` и возьмите строку
   `SHA256` из раздела отпечатков сертификата.
2. Откройте [Actions → Persistent APK Signing](https://github.com/piDRILLA141/WakeUp-Android/actions/workflows/persistent-apk-signing.yml).
   Нажмите **Run workflow**, выберите **build/downloadable-debug-apk** и вставьте
   публичный отпечаток в **expected_certificate_sha256**. Двоеточия из `keytool`
   поддерживаются.
3. После завершения задания **build** выберите **Review deployments**. Сверьте
   commit SHA запуска и файл workflow на этом коммите. В частности, проверьте
   шаг **Sign and verify APK**, используемые actions и ветку. Затем подтвердите
   задание для **release-signing**.
4. После успешного завершения скачайте **podyom-persistent-apk** в разделе
   **Artifacts** этого запуска. Архив содержит `podyom-persistent.apk`,
   `CERTIFICATE-SHA256.txt`, `SHA256SUMS` и `SIGNING.md`. В распакованном каталоге
   проверяйте APK через `sha256sum -c SHA256SUMS` и
   `apksigner verify --verbose --print-certs podyom-persistent.apk`.

Первое задание собирает неподписанный APK и передаёт его вместе с ожидаемой
контрольной суммой. Подпись выполняется на отдельном GitHub-hosted runner после
подтверждения окружения. Каждый runner настраивает JDK 21 и Android SDK отдельно.
Для сборки нужны Android 36 и Build Tools 36.0.0, для подписи достаточно Build Tools 36.0.0.
Задание подписи не делает checkout, не использует кэш и не
запускает Gradle. Входной APK проверяется и выравнивается до передачи секретов. Все четыре секрета получает только шаг подписи. Пароли передаются
`apksigner` через переменные окружения, временный JKS удаляется при выходе, а
непроверенный APK не загружается. Отсутствующий секрет, неверный пароль или
несовпадение отпечатка останавливают сборку без тестовой подмены.

Первая постоянная сборка сохраняет идентификатор `ru.podyom` и версию проекта.
Обновление поверх старого тестового APK возможно только при совместимой подписи.
Сравните отпечаток предыдущего APK с `CERTIFICATE-SHA256.txt`. Сохраните
установленную копию и её данные при несовпадении. У первой и следующих сборок с
одним постоянным ключом отпечаток должен совпадать. Номер версии в следующих
релизах потребуется увеличивать отдельно.

[Ручной запуск и default branch](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)
· [Секреты GitHub Actions](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets)
· [apksigner](https://developer.android.com/tools/apksigner)
