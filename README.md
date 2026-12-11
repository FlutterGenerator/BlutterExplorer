# Blutter Explorer 1.0

[![Blutter Explorer Build](https://github.com/FlutterGenerator/BlutterExplorer/actions/workflows/build-apk.yml/badge.svg)](https://github.com/FlutterGenerator/BlutterExplorer/actions/workflows/build-apk.yml)

[![License Info](https://img.shields.io/badge/License-GPL--3.0-blue.svg?style=flat-square)](https://github.com/FlutterGenerator/BlutterExplorer/blob/main/LICENSE)

![](img1.jpg)
![](img2.jpg)

Просмотр вывода blutter (out.zip) на телефоне: поиск, закладки, граф вызовов.

Новое в 1.0:
- Экспорт списка: меню ⋮ → «Экспорт: текущий список» / «все закладки» / «закладки с кодом» (в файл .txt или текстом)
- История поиска: тап по строке поиска показывает последние запросы
- Граф вызовов на 2–3 уровня: на странице функции «Глубина графа: 1 2 3»
- Поиск по диапазону: `0x3a0000 0x3a6000` или `между 0x3a0000 и 0x3a6000` (можно добавить слово-фильтр)
- Подсветка asm: адреса, bl/ветвления, регистры, строки, [pp+0x…] (ссылки), включается в меню ⋮
- Несколько out.zip: у каждого свой индекс и свои закладки, переключение в меню ⋮ → «Индексы»

Сборка: Gradle (`app/`), minSdk 24, зависимостей нет. Исходники лежат в `app/src/main/java`.
