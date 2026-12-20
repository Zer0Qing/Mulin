#!/usr/bin/env python3
"""
check_localizations.py — Android 字符串资源完整性校验。

对比 values/(基准)与各 values-<locale>/ 目录下 XML 字符串资源的 key 差异,
报告每个 locale 缺失的 key。CI 中用于强制保证翻译完整性。

用法:
    python ci/script/check_localizations.py [--res-dir app/src/main/res] [--strict-locales en]

退出码:
    0 — strict locales(默认 en)无缺失 key 且所有 locale 资源类型匹配
    1 — 已发布语言声明不一致、缺失 key 或资源类型不匹配(CI 失败)

说明:
    v1.0.56: 新增 --strict-locales — 只有列出的 locale 缺失 key 才算失败;
    其他语言(es/ja/ko/pt/ru 等)缺失仅打印 WARN,不阻塞 CI。
    多语言翻译是增量工作,不应阻塞主功能发布;强制主语言(en)完整性即可。
"""

import argparse
from contextlib import redirect_stdout
import subprocess
from tempfile import NamedTemporaryFile
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

# Windows 中文控制台默认 GBK,而本脚本会打印 ✓/✗(不在 GBK 字符集内),
# 直接输出会抛 UnicodeEncodeError 并让 lanes lane 失败。统一切到 UTF-8。
try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:  # noqa: BLE001 - 环境不支持时不应影响检查本身
    pass

# 需要扫描的文件模式
STRING_FILE_PATTERN = "*.xml"
# 默认 values 目录名(基准)
DEFAULT_VALUES_DIR = "values"
# 支持的 locale 目录前缀
LOCALE_DIR_PREFIX = "values-"


def text_resources(path: Path):
    for item in ET.parse(path).getroot():
        if item.tag in {"string", "plurals", "string-array"} and item.get("name"):
            yield item


def extract_untranslatable_keys_from_file(path: Path) -> set:
    return {item.get("name") for item in text_resources(path) if item.get("translatable") == "false"}


def extract_all_keys(values_dir: Path) -> dict:
    """
    从 values 目录中提取所有 XML 文件的字符串 key。

    返回: {filename: set(keys)} 如 {"strings_ui_main.xml": {"key1", "key2"}}
    """
    result = {}
    if not values_dir.exists():
        return result
    for xml_file in sorted(values_dir.glob(STRING_FILE_PATTERN)):
        # Arrays also hold non-language data (e.g. font certificates). Keep the cross-kind
        # check for arrays, but require translated keys only for strings and plurals.
        result[xml_file.name] = {item.get("name") for item in text_resources(xml_file)
                                 if item.tag in {"string", "plurals"}}
    return result


def extract_resource_kinds(values_dir: Path) -> dict:
    """Collect named text resource kinds across files, ignoring XML comments."""
    result = {}
    for xml_file in sorted(values_dir.glob(STRING_FILE_PATTERN)):
        for item in text_resources(xml_file):
            result.setdefault(item.get("name"), set()).add(item.tag)
    return result


# Android format arguments may be reordered by translators. Compare positions and
# conversion families, ignoring %% and %n, rather than comparing the visible text.
FORMAT = re.compile(r"%(?:(\d+)\$)?([-#+ 0,(<]*)(?:\d+)?(?:\.\d+)?([tT][a-zA-Z]|[bBhHsScCdoxXeEfgGaA%n])")


def format_arguments(value: str) -> set[tuple[int, str]]:
    args = set()
    implicit = previous = 0
    for match in FORMAT.finditer(value):
        index, flags, conversion = match.groups()
        if conversion in ("%", "n"):
            continue
        if index:
            previous = int(index)
        elif "<" not in flags:
            implicit += 1
            previous = implicit
        family = next((label for chars, label in (("dox", "integer"), ("efga", "float"))
                       if conversion.lower() in chars), conversion[0].lower())
        args.add((previous, family))
    return args


def resource_formats(directory: Path) -> dict:
    result = {}
    for path in sorted(directory.glob(STRING_FILE_PATTERN)):
        for item in text_resources(path):
            if item.tag == "string-array" or item.get("formatted") == "false":
                continue
            name = item.get("name")
            if item.tag == "string":
                result[name, None] = format_arguments("".join(item.itertext()))
            else:
                for variant in item.findall("item"):
                    quantity = variant.get("quantity", "")
                    result[name, quantity] = format_arguments("".join(variant.itertext()))
                if (name, "other") not in result:
                    raise ValueError(f"{path}: plural {name} has no other form")
    return result


def find_locale_dirs(res_dir: Path) -> list:
    """找到所有 values-* 目录(排除 values-night 等非语言目录)。"""
    locales = []
    if not res_dir.exists():
        return locales
    for d in sorted(res_dir.iterdir()):
        if not d.is_dir():
            continue
        name = d.name
        if not name.startswith(LOCALE_DIR_PREFIX):
            continue
        # 排除非语言目录(values-night, values-v31 等)
        suffix = name[len(LOCALE_DIR_PREFIX):]
        if re.match(r"v\d+", suffix) or suffix in ("night", "land", "port", "desk", "car", "television", "appliance", "watch", "small", "normal", "large", "xlarge", "hdpiv", "wdpiv"):
            continue
        locales.append(d)
    return locales


def normalize_locale_name(name: str) -> str:
    """Accept either Android resource directory names or plain locale codes."""
    return name[len(LOCALE_DIR_PREFIX):] if name.startswith(LOCALE_DIR_PREFIX) else name


ANDROID_NAME = "{http://schemas.android.com/apk/res/android}name"
LOCALE_TAG = re.compile(
    r"[a-zA-Z]{2,3}(?:-[a-zA-Z]{4})?(?:-(?:[a-zA-Z]{2}|[0-9]{3}))?"
    r"(?:-(?:[a-zA-Z0-9]{5,8}|[0-9][a-zA-Z0-9]{3}))*"
)
ANDROID_REGION = re.compile(r"-r([a-zA-Z]{2}|[0-9]{3})$")
APP_LANGUAGE_ENUM = re.compile(r"\benum\s+class\s+Language\s*\([^)]*\)\s*\{([^}]*)\}", re.DOTALL)
APP_LANGUAGE_ENTRY = re.compile(
    r'[A-Z][A-Z0-9_]*\s*\(\s*"([^"]+)"\s*,\s*"[^"]+"\s*,\s*R\.string\.\w+\s*,?\s*\)\s*[,;]?'
)
KOTLIN_COMMENT = re.compile(r"/\*.*?\*/|//[^\n]*", re.DOTALL)


def published_locale_key(code: str) -> str | None:
    if code.startswith("b+"):
        code = code[2:].replace("+", "-")
    code = ANDROID_REGION.sub(r"-\1", code)
    return code.lower() if LOCALE_TAG.fullmatch(code) else None


def read_app_language_codes(app_locales: Path) -> list[str]:
    source = KOTLIN_COMMENT.sub("", app_locales.read_text(encoding="utf-8"))
    match = APP_LANGUAGE_ENUM.search(source)
    if match is None:
        raise ValueError("未找到 AppLocales.Language")
    body = match.group(1)
    codes = APP_LANGUAGE_ENTRY.findall(body)
    if not codes or APP_LANGUAGE_ENTRY.sub("", body).strip():
        raise ValueError("无法完整读取 AppLocales.Language 的语言码")
    return codes


def check_published_locales(res_dir: Path, app_locales: Path) -> int:
    """Ensure both language selectors expose the same backed locale tags."""
    config = res_dir / "xml" / "locales_config.xml"
    try:
        root = ET.parse(config).getroot()
        if root.tag != "locale-config":
            raise ValueError(f"{config} 的根元素应为 locale-config")
        sources = (
            (config, [entry.get(ANDROID_NAME, "") for entry in root.findall("locale")]),
            (app_locales, read_app_language_codes(app_locales)),
        )
        declared = []
        has_error = False
        for path, codes in sources:
            keys = set()
            for code in codes:
                key = published_locale_key(code)
                if key is None or key in keys:
                    print(f"ERROR: {path}: 无效或重复语言码 {code!r}", file=sys.stderr)
                    has_error = True
                else:
                    keys.add(key)
            declared.append(keys)

        xml_codes, app_codes = declared
        for path, missing in ((config, app_codes - xml_codes), (app_locales, xml_codes - app_codes)):
            for key in sorted(missing):
                print(f"ERROR: {path}: 缺少已发布语言 {key}", file=sys.stderr)
                has_error = True

        resource_codes = {
            published_locale_key(normalize_locale_name(directory.name))
            for directory in find_locale_dirs(res_dir)
            if extract_resource_kinds(directory)
        }
        for key in sorted((xml_codes | app_codes) - resource_codes):
            print(f"ERROR: {res_dir}: 已发布语言 {key} 缺少字符串资源包", file=sys.stderr)
            has_error = True
    except (ET.ParseError, OSError, ValueError) as error:
        print(f"ERROR: 无法校验 {config} 与 {app_locales}: {error}", file=sys.stderr)
        return 1
    return int(has_error)


def check_locale(res_dir: Path, verbose: bool = False, strict_locales: set = None) -> int:
    """
    校验所有 locale 的 key 完整性。

    返回: 0 表示严格语言完整且所有语言资源类型匹配,否则返回 1
    """
    default_dir = res_dir / DEFAULT_VALUES_DIR
    baseline = extract_all_keys(default_dir)
    baseline_kinds = extract_resource_kinds(default_dir)
    formats = resource_formats(default_dir)
    # 自称/专有名词类 key 只存在于 values/,各 locale 不复制它们,所以不参与缺失比对。
    baseline_untranslatable = set()
    for xml_file in sorted(default_dir.glob(STRING_FILE_PATTERN)):
        baseline_untranslatable |= extract_untranslatable_keys_from_file(xml_file)
    strict_locale_codes = {
        normalize_locale_name(locale) for locale in (strict_locales or set())
    }

    if not baseline:
        print(f"ERROR: 基准目录 {default_dir} 无 XML 字符串资源文件", file=sys.stderr)
        return 1

    total_baseline_keys = sum(len(keys) for keys in baseline.values())
    print(f"基准目录: {default_dir}")
    print(f"基准文件数: {len(baseline)}, 基准 key 总数: {total_baseline_keys}")
    print()

    locale_dirs = find_locale_dirs(res_dir)
    absent = strict_locale_codes - {normalize_locale_name(d.name) for d in locale_dirs}
    for code in sorted(absent):
        print(f"ERROR: 缺少严格语言包 {code}", file=sys.stderr)
    if not locale_dirs:
        print("WARNING: 未找到任何 values-* locale 目录", file=sys.stderr)
        return int(bool(absent))

    total_missing = 0
    total_type_mismatches = 0
    optional_missing = 0
    parameter_errors = 0

    for locale_dir in locale_dirs:
        locale_name = locale_dir.name
        locale_keys = extract_all_keys(locale_dir)
        locale_kinds = extract_resource_kinds(locale_dir)
        type_mismatches = {
            key: (baseline_kinds[key], kinds)
            for key, kinds in locale_kinds.items()
            if key in baseline_kinds and kinds != baseline_kinds[key]
        }
        total_type_mismatches += len(type_mismatches)
        for (key, quantity), args in resource_formats(locale_dir).items():
            expected = formats.get((key, quantity))
            if quantity is not None and expected is None:
                # Extra categories can omit a quantity (e.g. "one member") but cannot change its type.
                expected = formats.get((key, "other"))
                if expected is not None and args <= expected:
                    continue
            if expected is not None and args != expected:
                form = f" quantity={quantity}" if quantity is not None else ""
                print(f"    FORMAT MISMATCH {locale_name} {key}{form} expected={sorted(expected)} actual={sorted(args)}")
                parameter_errors += 1

        locale_total = sum(len(keys) for keys in locale_keys.values())
        # v1.0.56: 改为跨文件 key 集合比对 — key 分布在不同 strings_*.xml 是合法的
        #   (如 onboarding_* 中文在 strings_features.xml、英文在 strings.xml),
        #   资源合并只看 key 唯一性;按文件比对会误报缺失并误导补翻译。
        baseline_all = set().union(*baseline.values())
        locale_all = set().union(*locale_keys.values())
        missing_keys = (baseline_all - baseline_untranslatable) - locale_all
        extra_keys = locale_all - baseline_all if verbose else set()

        missing_count = len(missing_keys)
        # v1.0.56: strict locale 缺失才累计失败;其他语言缺失仅警告
        is_strict = normalize_locale_name(locale_name) in strict_locale_codes
        if is_strict:
            total_missing += missing_count
        else:
            optional_missing += missing_count

        if missing_count == 0:
            status = "OK"
        else:
            status = f"MISSING {missing_count} keys" + (" (FAIL)" if is_strict else " (WARN)")
        if type_mismatches:
            status += f"; TYPE MISMATCH {len(type_mismatches)} (FAIL)"
        print(f"  {locale_name}: {locale_total} keys [{status}]")
        for key, (expected, actual) in sorted(type_mismatches.items()):
            print(
                f"    TYPE MISMATCH: {key}: expected {', '.join(sorted(expected))}; "
                f"found {', '.join(sorted(actual))}"
            )

        if missing_keys:
            for key in sorted(missing_keys):
                print(f"    MISSING: {key}")

        if verbose and extra_keys:
            for key in sorted(extra_keys):
                print(f"    EXTRA:   {key}")

    print()
    print(f"非严格语言缺失总数 {optional_missing}")
    if parameter_errors:
        print(f"FORMAT MISMATCH errors={parameter_errors}", file=sys.stderr)
    if absent or parameter_errors:
        return 1
    if total_type_mismatches:
        print(f"✗ Resource kind mismatches: {total_type_mismatches}", file=sys.stderr)
        if total_missing == 0:
            return 1
    if total_missing == 0:
        print(f"✓ strict locales({', '.join(sorted(strict_locales))}) 翻译完整(0 缺失)")
        return 0
    else:
        print(f"✗ 翻译不完整: {total_missing} 个 key 缺失(strict locales: {', '.join(sorted(strict_locales))})", file=sys.stderr)
        return 1


def changed_keys(res: Path, base: str) -> set[str]:
    """Compare entire resource elements, including edits on continuation lines and deleted keys."""
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=res, stderr=subprocess.PIPE)

    def elements(data):
        return {item.attrib["name"]: ET.tostring(item, encoding="unicode").strip()
                for item in ET.fromstring(data) if "name" in item.attrib}

    prefix = git("rev-parse", "--show-prefix").decode().strip()
    paths = git("diff", "--name-only", "--no-renames", "--relative", "-z", base, "--", ".")
    paths += git("ls-files", "--others", "--exclude-standard", "-z", "--", ".")
    tracked = set(git("ls-tree", "-r", "-z", "--name-only", base, "--", ".").split(b"\0"))
    changed = set()
    for raw in set(paths.split(b"\0")):
        path = os.fsdecode(raw)
        if not re.fullmatch(r"values[^/]*/[^/]+\.xml", path):
            continue
        old = elements(git("show", f"{base}:{prefix}{path}")) if raw in tracked else {}
        new = elements((res / path).read_bytes()) if (res / path).exists() else {}
        changed.update(k for k in old.keys() | new.keys() if old.get(k) != new.get(k))
    return changed


def compact(lines, changed: set[str]):
    # Several locales often have exactly the same omissions. Name each changed key only once.
    locale = None
    missing = {}
    for line in lines:
        if line.startswith("  values-"):
            locale = line.strip().split(":", 1)[0] if "(WARN)" in line else None
        if locale and line.startswith("    MISSING: "):
            key = line.split(": ", 1)[1].strip()
            if key in changed:
                missing.setdefault(key, []).append(locale)
            continue
        yield line
    groups = {}
    for key, locales in sorted(missing.items()):
        groups.setdefault(tuple(locales), []).append(key)
    for locales, keys in groups.items():
        yield f"    MISSING changed ({', '.join(locales)}): {', '.join(keys)}\n"


def main():
    parser = argparse.ArgumentParser(description="Android 字符串资源完整性校验")
    parser.add_argument(
        "--res-dir",
        help="Android res 目录路径(默认: app/src/main/res；自定义时只检查资源，除非指定 --app-locales)",
    )
    parser.add_argument(
        "--app-locales",
        type=Path,
        help="与 XML 一起核对的 AppLocales.kt 路径",
    )
    parser.add_argument(
        "--verbose",
        action="store_true",
        help="显示额外信息(包括 locale 中多余的 key)",
    )
    parser.add_argument(
        "--strict-locales",
        default="en",
        help="缺失 key 会导致失败的 locale(逗号分隔,默认: en);其他语言缺失仅警告",
    )
    parser.add_argument("--base", default="HEAD", help="变更键对照的 Git 基准")
    parser.add_argument("--detail-log", type=Path, help="完整语言检查日志")
    args = parser.parse_args()
    strict_locales = {
        normalize_locale_name(locale.strip())
        for locale in args.strict_locales.split(",")
        if locale.strip()
    }

    res_dir = Path(args.res_dir or 'app/src/main/res').resolve()
    if not res_dir.exists():
        print(f"ERROR: res 目录不存在: {res_dir}", file=sys.stderr)
        sys.exit(2)

    app_locales = args.app_locales
    if args.res_dir is None and app_locales is None:
        app_locales = res_dir.parent / "java/io/zer0/muse/util/AppLocales.kt"
    published = check_published_locales(res_dir, app_locales) if app_locales else 0
    try:
        changed = changed_keys(res_dir, args.base)
    except (OSError, subprocess.SubprocessError, ET.ParseError) as error:
        print(f"变更键未知 ({type(error).__name__})，请核对完整日志", file=sys.stderr)
        changed = set()
    if args.detail_log:
        log = args.detail_log.open("x", encoding="utf-8")
    else:
        directory = Path("build/ci")
        directory.mkdir(parents=True, exist_ok=True)
        log = NamedTemporaryFile(mode="w", encoding="utf-8", dir=directory,
                                 prefix="localizations-", suffix=".log", delete=False)
    print(f"语言明细 {log.name}")
    with log, redirect_stdout(log):
        code = check_locale(res_dir, verbose=args.verbose, strict_locales=strict_locales)
    with open(log.name, encoding="utf-8") as lines:
        for line in (lines if args.verbose else compact(lines, changed)):
            print(line, end="")
    sys.exit(code or published)


if __name__ == "__main__":
    main()
