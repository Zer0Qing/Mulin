#!/usr/bin/env python3
"""Regression tests for extra Room database migration coverage."""

import sys
import tempfile
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parents[1] / "script"
sys.path.insert(0, str(SCRIPT_DIR))

from check_migration_coverage import check_extra_db_static_chain


DB_SOURCE = """
@Database(version = 3)
abstract class MemoryDb {
    val MIGRATION_1_2 = object : Migration(1, 2) {}
    val MIGRATION_2_3 = object : Migration(2, 3) {}
}
"""


def write(path: Path, text: str) -> Path:
    path.write_text(text, encoding="utf-8")
    return path


def test_memory_database_registration_and_test_coverage():
    with tempfile.TemporaryDirectory() as raw_dir:
        root = Path(raw_dir)
        db = write(root / "MemoryDb.kt", DB_SOURCE)
        builder = write(
            root / "MemoryModule.kt",
            ".addMigrations(MemoryDb.MIGRATION_1_2, MemoryDb.MIGRATION_2_3)",
        )
        test = write(
            root / "MemoryDbMigrationTest.kt",
            "MemoryDb.MIGRATION_1_2\nMemoryDb.MIGRATION_2_3",
        )

        failures = [0]
        check_extra_db_static_chain(
            db,
            "MemoryDb",
            1,
            failures,
            registration_path=builder,
            test_path=test,
        )
        assert failures == [0], failures


def test_memory_database_missing_registration_fails():
    with tempfile.TemporaryDirectory() as raw_dir:
        root = Path(raw_dir)
        db = write(root / "MemoryDb.kt", DB_SOURCE)
        builder = write(root / "MemoryModule.kt", ".addMigrations(MemoryDb.MIGRATION_2_3)")
        test = write(root / "MemoryDbMigrationTest.kt", "MemoryDb.MIGRATION_2_3")

        failures = [0]
        check_extra_db_static_chain(
            db,
            "MemoryDb",
            1,
            failures,
            registration_path=builder,
            test_path=test,
        )
        assert failures[0] > 0


def test_memory_database_missing_test_reference_fails():
    with tempfile.TemporaryDirectory() as raw_dir:
        root = Path(raw_dir)
        db = write(root / "MemoryDb.kt", DB_SOURCE)
        builder = write(
            root / "MemoryModule.kt",
            ".addMigrations(MemoryDb.MIGRATION_1_2, MemoryDb.MIGRATION_2_3)",
        )
        test = write(root / "MemoryDbMigrationTest.kt", "MemoryDb.MIGRATION_2_3")

        failures = [0]
        check_extra_db_static_chain(
            db,
            "MemoryDb",
            1,
            failures,
            registration_path=builder,
            test_path=test,
        )
        assert failures[0] > 0


def test_memory_database_companion_version_constant_resolves():
    with tempfile.TemporaryDirectory() as raw_dir:
        root = Path(raw_dir)
        db = write(
            root / "MemoryDb.kt",
            """
            @Database(version = MemoryDb.MEMORY_DB_VERSION)
            abstract class MemoryDb {
                companion object {
                    const val MEMORY_DB_VERSION = 3
                }
                val MIGRATION_1_2 = object : Migration(1, 2) {}
                val MIGRATION_2_3 = object : Migration(2, 3) {}
            }
            """,
        )
        builder = write(
            root / "MemoryModule.kt",
            ".addMigrations(MemoryDb.MIGRATION_1_2, MemoryDb.MIGRATION_2_3)",
        )
        test = write(
            root / "MemoryDbMigrationTest.kt",
            "MemoryDb.MIGRATION_1_2\nMemoryDb.MIGRATION_2_3",
        )

        failures = [0]
        check_extra_db_static_chain(
            db,
            "MemoryDb",
            1,
            failures,
            registration_path=builder,
            test_path=test,
        )
        assert failures == [0], failures


def test_migration_registry_list_is_followed_through_room_wrapper():
    with tempfile.TemporaryDirectory() as raw_dir:
        root = Path(raw_dir)
        db = write(root / "MemoryDb.kt", DB_SOURCE)
        builder = write(
            root / "MemoryModule.kt",
            """
            .addMigrations(*MigrationRegistry(all = migrations(context)).timed())
            internal fun migrations(context: Context): List<Migration> = listOf(
                MemoryDb.MIGRATION_1_2,
                // MemoryDb.MIGRATION_9_10 is historical text, not a registration.
                MemoryDb.MIGRATION_2_3,
            )
            """,
        )
        test = write(
            root / "MemoryDbMigrationTest.kt",
            "MemoryDb.MIGRATION_1_2\nMemoryDb.MIGRATION_2_3",
        )

        failures = [0]
        check_extra_db_static_chain(
            db,
            "MemoryDb",
            1,
            failures,
            registration_path=builder,
            test_path=test,
        )
        assert failures == [0], failures


MINI_PHONE_SOURCE = """
internal const val MINI_PHONE_DB_VERSION: Int = 3
internal val MINI_PHONE_MIGRATION_1_2: Migration = object : Migration(1, 2) {}
internal val MINI_PHONE_MIGRATION_2_3: Migration = object : Migration(2, 3) {}
@Database(version = MINI_PHONE_DB_VERSION)
abstract class MiniPhoneDb
"""


def test_mini_phone_registration_and_schema():
    registrations = "MINI_PHONE_MIGRATION_1_2, MINI_PHONE_MIGRATION_2_3"
    valid_schema = '{"database":{"version":3}}'
    cases = [
        (registrations, valid_schema, MINI_PHONE_SOURCE, 0),
        ("MINI_PHONE_MIGRATION_1_2, /* MINI_PHONE_MIGRATION_2_3 */", valid_schema, MINI_PHONE_SOURCE, 2),
        ("MINI_PHONE_MIGRATION_1_2, Other.MIGRATION_2_3", valid_schema, MINI_PHONE_SOURCE, 2),
        (registrations + ", MINI_PHONE_MIGRATION_2_3", valid_schema, MINI_PHONE_SOURCE, 1),
        (registrations, None, MINI_PHONE_SOURCE, 1),
        (registrations, '{"database":{"version":2}}', MINI_PHONE_SOURCE, 1),
        (registrations, '{"database":{"version":3.0}}', MINI_PHONE_SOURCE, 1),
        (registrations, valid_schema, MINI_PHONE_SOURCE.replace("Migration(2, 3)", "Migration(2, 4)"), 1),
    ]
    for tokens, schema, source, expected_failures in cases:
        with tempfile.TemporaryDirectory() as raw_dir:
            root = Path(raw_dir)
            db = write(root / "MiniPhoneDb.kt", source + f"\nroom.addMigrations({tokens})")
            if schema is not None:
                write(root / "3.json", schema)
            failures = [0]
            check_extra_db_static_chain(db, "MiniPhoneDb", 1, failures, mini_phone_schema_dir=root)
            assert failures == [expected_failures], (tokens, schema, failures)


if __name__ == "__main__":
    test_memory_database_registration_and_test_coverage()
    test_memory_database_missing_registration_fails()
    test_memory_database_missing_test_reference_fails()
    test_memory_database_companion_version_constant_resolves()
    test_migration_registry_list_is_followed_through_room_wrapper()
    test_mini_phone_registration_and_schema()
    print("all migration coverage tests passed")
