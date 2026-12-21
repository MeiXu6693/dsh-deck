# Translation tools / 翻译工具

These commands use only the Python 3.10+ standard library. They need neither a JDK nor an Android SDK and can be run from the repository root.

这些命令只依赖 Python 3.10+ 标准库，不需要 JDK 或 Android SDK，在仓库根目录运行即可。

```sh
python3 tools/i18n/translations.py check
python3 tools/i18n/translations.py export --output translations.csv
python3 -m unittest discover -s tools/i18n -v
```

## Resource checks / 资源检查

`check` compares `string`, `plurals` and `string-array` entries in `strings*.xml` with the default English `values/` folder. It reports missing and extra keys by resource type, allows entries to move between files, and excludes default entries marked `translatable="false"`. It also detects malformed XML, duplicate resources, invalid plural quantities, a missing plural `other` item, array length differences and dropped format arguments.

The check compares argument positions and conversion types for strings, array items and plural `other` forms. Numbered arguments may move. Sparse positions in the default string indicate alternatives such as a month name or number, so those strings keep a count check. Literal percent pairs (`%%`) consume no argument. Plural categories follow each language.

The Persian catalog has received an initial linguistic review. Review it in context on a device before release, especially security, privacy, payments and irreversible actions.

Language folders are discovered automatically, including legacy Android language codes and BCP 47 folders such as `values-b+zh+Hant`. Configuration overlays such as `values-night` and `values-zh-v31` are ignored. `check` reports the number it actually discovers.

Exit codes are **0** for success, **1** for reported translation differences and **2** for invalid resources or I/O errors. The CLI job in [`.github/workflows/ci.yml`](../../.github/workflows/ci.yml) runs these tests and this check on Python 3.12.

Run `bash tools/maintenance/verify.sh cli app` from the repository root after editing translations. The resource check discovers folders and counts formatting arguments. Verify language selection, plural forms and rendered formatting on a development device.

`check` 以英文 `values/` 为基准，对比各语言 `strings*.xml` 中的字符串、复数和字符串数组，按资源类型报告缺失和多余 key。条目可以跨文件移动；英文里标为 `translatable="false"` 的条目不参与对比。工具还检查 XML 语法、重复资源、非法复数数量词、缺少 `other`、数组长度差异和格式参数遗漏。

普通字符串、数组项和复数的 `other` 项会核对参数编号与转换类型。编号参数可以调换顺序，`%%` 是字面百分号。默认文案的编号有空位时只核对数量，例如同一日期可按语言选择数字月份或月份名称。复数类别按各语言分别处理。

工具自动发现语言目录，支持安卓旧语言代码及 `values-b+zh+Hant` 这样的 BCP 47 目录，忽略 `values-night`、`values-zh-v31` 等配置覆盖目录。`check` 会报告实际发现的语种数。

返回码：**0** 为通过，**1** 为发现译文差异，**2** 为资源无效或文件读写错误。现有 [`.github/workflows/ci.yml`](../../.github/workflows/ci.yml) 的 `cli (Python)` job 会在 Python 3.12 下运行工具测试和资源检查。

修改译文后，在仓库根目录执行 `bash tools/maintenance/verify.sh cli app`。资源检查可发现语言目录并核对格式参数。请在开发设备上核对应用语言选择、复数形式和显示效果。

## Reference CSV / 翻译对照表

`export` writes UTF-8 CSV with a BOM for spreadsheet applications. Its columns are:

- `key`, `type`: resource name and type.
- `item`: blank for a string, a quantity for a plural, or a zero-based array index.
- `source`: default English file relative to the resource directory.
- `context`: XML comments immediately before the English entry.
- One column per discovered resource folder: `values`, `values-zh`, `values-b+zh+Hant`, then the other languages, including `values-ar`.

Each plural quantity and array item gets its own row. Quantities used only by a translation are included; missing items remain blank rather than being filled with English. Inline XML, Android backslash escapes, placeholders, commas, newlines and right-to-left text are preserved as cell content. The parent directory of `--output` must exist, and an existing file is overwritten.

The CSV is for reading and translation review only, **not for automatic import**. Do not commit generated CSV files. Edit the XML resources, preserve their escaping and formatting arguments, then run both the resource checks and Android build.

`export` 生成带 UTF-8 BOM 的 CSV，方便表格软件打开。列包括：

- `key`、`type`：资源名称和类型。
- `item`：字符串留空，复数填数量词，数组填从零开始的下标。
- `source`：英文来源文件相对于资源目录的路径。
- `context`：英文条目前相邻的 XML 注释。
- 每个实际发现的资源目录一列：`values`、`values-zh`、`values-b+zh+Hant`，然后是包括 `values-ar` 在内的其他语言。

每个复数数量词和数组项单独占一行；只在某种语言中使用的复数数量词也会导出，缺失项留空，不自动回填英文。内联 XML、安卓反斜杠转义、占位符、逗号、换行和从右向左文本都保留在单元格中。`--output` 的父目录必须已存在，同名文件会被覆盖。

CSV 只供阅读和翻译核对，**不支持自动导入**，生成的 CSV 不要提交到仓库。贡献译文时请修改 XML，保留转义和格式参数，再运行资源检查及 Android 构建。
