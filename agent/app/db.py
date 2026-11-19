from __future__ import annotations

from contextlib import contextmanager
from typing import Iterator

import pymysql
from pymysql.cursors import DictCursor

from .config import Settings


class Database:
    def __init__(self, settings: Settings) -> None:
        self._settings = settings

    @contextmanager
    def connection(self) -> Iterator[pymysql.connections.Connection]:
        conn = pymysql.connect(
            host=self._settings.mysql_host,
            port=self._settings.mysql_port,
            user=self._settings.mysql_user,
            password=self._settings.mysql_password,
            database=self._settings.mysql_database,
            charset="utf8mb4",
            cursorclass=DictCursor,
            autocommit=False,
            connect_timeout=3,
            read_timeout=10,
            write_timeout=10,
        )
        try:
            yield conn
        finally:
            conn.close()

    def user_status(self, user_id: int) -> int | None:
        with self.connection() as conn:
            with conn.cursor() as cursor:
                cursor.execute("SELECT status FROM `user` WHERE id = %s", (user_id,))
                row = cursor.fetchone()
                return None if row is None else row["status"]
