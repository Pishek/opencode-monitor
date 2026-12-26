# OpenCode Monitor

Виджет для **PyCharm и GoLand** показывает активные сессии OpenCode из Air и терминала. Если основной агент закончил ход, а сабагенты продолжают работу, видно, кого он ждёт.

<p><img src="docs/images/monitor.png" width="504" alt="Build ждёт двух сабагентов: один тестирует фильтры в ветке test/filters, второй замеряет время ответа в worktree bench. Проверка индексов завершена."></p>

Нажмите **OpenCode** в строке состояния. Сверху раскрыты активные сессии, ниже — пять последних завершённых. В свёрнутой строке видны результат, текущая ветка Git (если известна) и время завершения. Нажмите на строку, чтобы увидеть длительность и сабагентов.

Чтобы **открыть чат в Air**, наведите курсор на агента или сабагента и нажмите **↗**. Стрелка появляется, если виджет нашёл в Air чат с тем же ID сессии.

## Установка

Нужны IDE версии **2026.3** и локальный **OpenCode CLI** с командой `opencode api get` (проверено на 2.6.6).

**1.** В **Settings → Plugins** нажмите на шестерёнку и выберите **Manage Plugin Repositories…**

<p><img src="docs/images/repositories.png" width="504" alt="В меню шестерёнки справа от поиска выделен пункт Manage Plugin Repositories."></p>

**2.** Нажмите **+**, вставьте адрес репозитория и подтвердите кнопкой **OK**.

```text
https://github.com/Pishek/opencode-monitor/releases/latest/download/updatePlugins.xml
```

<p><img src="docs/images/catalog.png" width="504" alt="В окне Custom Plugin Repositories кнопка плюс находится над полем адреса, а OK — внизу справа."></p>

**3.** В **Plugins** найдите **OpenCode Monitor** и нажмите **Install**. Перезапустите IDE, если она попросит.

<p><img src="docs/images/install.png" width="504" alt="В результатах поиска кнопка Install находится справа от OpenCode Monitor."></p>

Запустите задачу OpenCode в доверенном локальном проекте. В строке состояния появится счётчик активных сессий.

<details>
<summary>Если плагин уже установлен из ZIP</summary>

Выполните шаги 1 и 2. В карточке **OpenCode Monitor → Additional Info → Updates from** выберите добавленный репозиторий и нажмите **OK**. При предупреждении **Cannot update plugin** тот же список открывает ссылка **Choose where to get updates from**. Для немедленной проверки запустите **Check for Updates**.

</details>

<details>
<summary>Если виджета или сессии не видно</summary>

- В контекстном меню строки состояния включите **OpenCode Monitor**. В безопасном режиме IDE мониторинг отключён.
- Если виджет показывает «Нет данных», нажмите на него, чтобы увидеть причину. Проверьте `opencode --version` и `opencode api get /api/project` в терминале. IDE ищет CLI в `PATH`, `~/.opencode/bin` и `~/.local/bin`.
- Air и CLI должны использовать общее локальное хранилище OpenCode. После перезапуска IDE виджет загружает историю из OpenCode. Если после смены `origin` у репозитория несколько ID проекта, виджет объединяет их сессии. В выборку входят 100 последних неархивных записей. Если часть дерева за её пределами, история может быть неполной.

</details>

<details>
<summary>Как читать статусы и какие данные видит плагин</summary>

Синий индикатор означает работу. Фиолетовая пауза означает, что основной агент завершил ход, а сабагенты ещё работают. В этом состоянии таймер показывает время ожидания. Запрос ввода пользователя через этот API определить нельзя.

Если после перезапуска IDE OpenCode всё ещё считает старый ход активным, виджет сверяет его с Air. Для прерванного хода время окончания оценивается по последнему обновлению OpenCode. Если Air не может подтвердить прерывание, таймер продолжает идти.

Справа от задачи видна ветка отдельного worktree. Две расходящиеся стрелки обозначают каталог без именованной ветки или количество найденных worktree. Наведите курсор на задачу, чтобы увидеть полные пути. Если определить каталог не удалось, подписи не будет.

При нескольких worktree плагин может запросить через локальный CLI до пяти последних сообщений ассистента на сабагента, даже при закрытом списке. Это возможно во время работы сабагента и в первую минуту после завершения. После перезапуска IDE подпись удалённого worktree может пропасть.

Ответ включает текст и результаты инструментов. Для определения worktree плагин использует только пути из вызовов `shell`, `edit`, `write` и `patch`. Он не сохраняет ответы на диске и не отправляет телеметрию.

Плагин не меняет настройки OpenCode и прокси. Удалить его можно через **Settings → Plugins → OpenCode Monitor → Uninstall**.

</details>

<details>
<summary>Сборка и выпуск версии</summary>

Нужен JDK 25. В репозитории есть Gradle Wrapper. Без `platformPath` Gradle загрузит PyCharm 2026.3.2. Пример с уже установленной IDE на macOS:

```sh
export JAVA_HOME="/Applications/PyCharm.app/Contents/jbr/Contents/Home"
./gradlew -PplatformPath=/Applications/PyCharm.app test buildPlugin verifyPluginStructure
./gradlew -PplatformPath=/Applications/PyCharm.app verifyPlugin
```

Для GoLand замените `PyCharm.app` на `GoLand.app`. Архив появится в `build/distributions/`. Проверка `verifyPlugin` запускает IntelliJ Plugin Verifier для выбранной IDE.

[GitHub Actions](https://github.com/Pishek/opencode-monitor/actions/workflows/release.yml) проверяет PR в `main` без публикации. Каждый push в `main`, включая слияние PR, запускает выпуск. CI увеличивает patch-версию (например, с `0.3.4` до `0.3.5`), запускает тесты и проверяет сборку. Затем создаёт тег на проверенном коммите и публикует ZIP и `updatePlugins.xml` в одном релизе. Вручную менять версию и отправлять тег не нужно.

Дождитесь успешного завершения **publish** и вызовите **Check for Updates** в IDE с подключённым каталогом. При сбое откройте запуск в Actions и выберите **Re-run all jobs**. Если коммит уже вошёл в релиз, повторный запуск пропустит публикацию.

Локальная сборка получает версию `0.0.0-dev`. Чтобы собрать ZIP и каталог для конкретной версии без публикации, укажите тег: `./gradlew -PreleaseTag=v0.3.5 test verifyPluginStructure buildUpdateRepository`.

</details>

[Спецификация](SPEC.md) · [Релизы](https://github.com/Pishek/opencode-monitor/releases) · [Справка PyCharm](https://www.jetbrains.com/help/pycharm/managing-plugins.html#repos) · [Справка GoLand](https://www.jetbrains.com/help/go/managing-plugins.html#repos)
