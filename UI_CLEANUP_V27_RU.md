# Nobiam Hub v27 — очистка экранов и Liquid Glass View All

## Сохранённые разделы приложения

- Главная (MainActivity)
- Версии (InstancesActivity)
- Настройки (SettingsActivity)
- Аккаунт (AccountsActivity)
- About (AboutActivity)
- Миры (ContentListActivity / TYPE_WORLDS)
- Resource Packs (ContentListActivity / TYPE_RESOURCE_PACKS)
- Behavior Packs (ContentListActivity / TYPE_BEHAVIOR_PACKS)
- Quick Launch (QuickLaunchActivity)
- Custom Flat World (CustomFlatWorldActivity)
- View All — отдельная страница ContentManagementActivity

Внутренний список контента принимает только три пользовательские категории: Миры, Resource Packs и Behavior Packs. Старые типы skin packs, screenshots и отдельный server list больше не открываются через этот экран. Добавление серверов в Quick Launch сохранено.

## Удалённые экраны и остатки UI

Удалены пользовательские экраны World Editor, Options Editor, Instance Settings, CurseForge и Content Details, их регистрации в AndroidManifest, связанные исходники/макеты и специализированные UI-адаптеры.

Также удалены старые элементы списка «Редактировать мир» и «Настройки экземпляра», которые оставались в XML после удаления обработчиков. Удалены остаточные launcher rail/avatar/sign-in ID, ресурсы, цвета, стили и dimens.

## View All

Страница ContentManagementActivity оформлена в стиле Liquid Glass Nobiam Hub: стеклянная поверхность, заголовок, бейдж выбранной версии, селектор места хранения, зелёная кнопка Import и три стеклянные карточки-категории со счётчиками — Worlds, Resource Packs и Behavior Packs. Сохранены существующие обработчики выбора хранилища, импорта и открытия списков.

## Навигация

Нижняя панель (`nav_card`) сохранена: те же пять пунктов, те же подписи, иконки и компоновка. Внешний вид нижней панели в `nav_bar.xml` не менялся; удалён только невидимый устаревший stub кнопки входа, не являвшийся частью панели.

Левый rail лаунчера удалён. Отдельный rail внутри игрового overlay меню модов сохранён: это внутриигровой интерфейс категорий HUD/модов, а не навигация самого лаунчера.

## Проверки

- Разобраны XML-ресурсы проекта: ошибок XML-синтаксиса не найдено.
- Поиск ссылок на удалённые launcher activities, старый launcher rail и удалённые кнопки не выявил оставшихся обращений.
- Java parser-проверка затронутых файлов не выявила синтаксических ошибок; полная компиляция не выполнялась.
- Gradle-сборку запустить не удалось: в среде нет Gradle 8.13, а скачивание дистрибутива заблокировано отсутствием сетевого доступа.

Готовность APK и поведение экранов на устройстве требуют отдельной Gradle-сборки и проверки на Android.
