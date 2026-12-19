# v32: макеты «Change background» и «Microsoft Login»

Оба экрана лежат на сетке 1610x720 (`HubStage`), все размеры в `px` взяты с макетов.

## Диалог «Change background»
- `res/layout/dialog_change_background.xml`, класс `ui/dialogs/BackgroundDialog.java` (заменил `AlertDialog` в `MainActivity.showBackgroundMenu`).
- Карточка 820x564 по центру, стекло `HubScene$Glass` (радиус 58), отступы 40/38/40/70.
- Затемнение фона `#800B1726`. Строки 96px (`#1AFFFFFF`), кружок иконки 60px, шеврон 14x24.
- Затемнение 0% / 25% / 50% = яркость 100 / 75 / 50, выбранный сегмент зелёный (`primary`).
- Иконки: `ic_bgd_image`, `ic_bgd_cube`, `ic_bgd_chevron`, `ic_bgd_close`.
- `Glass.sceneBlur=false` для диалога: он красится по живому, уже затемнённому экрану.

## Экран «Microsoft Login»
- `res/layout/activity_msft_login.xml`, `MsftLoginActivity` теперь наследует `BaseActivity` (язык, тема, обои, иммерсив).
- Левая карточка 520x624 (x=48), правая рамка 970x624 (x=592) с отступом 14px и WebView в скруглении 44px.
- Индикатор: зелёный сегмент 144px бегает по дорожке 424px; кнопка Cancel закрывает экран с `RESULT_CANCELED`.
- Клавиатура: `adjustPan`, чтобы сетка не сжималась.

## Верхняя панель и табы (как на макете)
- В плашке «Nobiam Hub» добавлен логотип `ic_nobiam_logo`, название набрано `hub_display` 30px.
- «Change background» и табы нижней панели: обычный вес вместо жирного.

## v33: страница входа Microsoft под макет
- Страница в WebView настоящая (login.live.com), поэтому внутри рамки добавляется только CSS: `res/raw/msft_login_theme.css`.
- `MsftLoginActivity.applyPageTheme` вставляет один `<style id="nobiam-msft-theme">` в `onPageStarted`, `onPageCommitVisible` и `onPageFinished`, и только на доменах Microsoft (`*.live.com`, `*.microsoftonline.com`).
- Стиль: фон `#F3F6F9`, белая карточка 440px с радиусом 24px и мягкой тенью, поле с нижней линией, синяя кнопка «Next» `#0067B8`.
- Скрипт ничего не читает и не отправляет: данные формы остаются на стороне Microsoft.
- Если Microsoft поменяет вёрстку, правится только CSS-файл.

## v34: экран Behavior packs по макету v2 (общий layout списков контента)
- `res/layout/activity_content_list.xml` переписан: вкладки Worlds / Resource packs / Behavior packs стали заголовком (hub_display 32px, активная белая с зелёным подчёркиванием `hub_tab_active`, остальные приглушены), под ними строка описания, справа поиск (стеклянная плашка 462x64) и «Import» 200x64, ниже одна стеклянная панель 312px.
- Левая карточка с большим кубом, отдельный заголовок и пунктирная рамка удалены; в `ContentListActivity` убраны `title_text` и `hub_side`.
- Макет общий для Worlds / Resource packs / Behavior packs, поэтому две другие вкладки уже получили новую раскладку; их проверка и правки идут отдельными шагами.
- Пустое состояние: арт 170x120, заголовок hub_display 36px, подпись 24px; на Worlds поднято над кнопкой «Custom Flat World».
- Карточки элементов списка (`item_resource_pack.xml`, `item_world.xml`) пока старые.
