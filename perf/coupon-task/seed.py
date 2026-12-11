#!/usr/bin/env python3
"""Generate data for the directional-coupon (定向发券) V1/V2 performance test.

Writes to --out (default target/perf/coupon-task):
  seed-users.sql   N user rows, ids --user-start .. --user-start+N-1
  coupons.sql      two sale_mode=3 coupons (V1/V2 template ids)
  bench-<N>.xlsx   header "userId" + N numeric rows

Requires: pip install openpyxl

Example:
  python perf/coupon-task/seed.py
  python perf/coupon-task/seed.py --users 10000 --user-start 200001 \
      --v1-template 880001 --v2-template 880002 --merchant-id 1
"""
import argparse
import os

# BCrypt hash from db/init/seed.sql; these users never log in, any valid hash works.
PWD_HASH = "$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S"


def write_users(path, start, count):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("SET NAMES utf8mb4;\n")
        f.write("USE locallife;\n")
        for base in range(0, count, 1000):
            rows = []
            for i in range(base, min(base + 1000, count)):
                uid = start + i
                phone = "198%08d" % (i + 1)
                rows.append("(%d,'%s','bench%05d','%s',0,0)" % (uid, phone, i + 1, PWD_HASH))
            f.write(
                "INSERT INTO `user` (id, phone, nickname, password_hash, status, is_admin) VALUES "
                + ",".join(rows)
                + " ON DUPLICATE KEY UPDATE nickname = VALUES(nickname);\n"
            )


def write_coupons(path, total, v1, v2, merchant_id):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("SET NAMES utf8mb4;\n")
        f.write("USE locallife;\n")
        f.write(
            "INSERT INTO coupon_template (id, merchant_id, title, threshold_amount,"
            " discount_amount, total_count, issued_count, per_user_limit, valid_days,"
            " status, sale_mode) VALUES\n"
        )
        f.write(
            "(%d,%d,'BENCH-V1 定向发券压测',100.00,10.00,%d,0,1,30,1,3),\n"
            % (v1, merchant_id, total)
        )
        f.write(
            "(%d,%d,'BENCH-V2 定向发券压测',100.00,10.00,%d,0,1,30,1,3);\n"
            % (v2, merchant_id, total)
        )


def write_excel(path, start, count):
    from openpyxl import Workbook  # imported late so the SQL-only path works without it

    wb = Workbook(write_only=True)
    ws = wb.create_sheet("users")
    ws.append(["userId"])
    for uid in range(start, start + count):
        ws.append([uid])
    wb.save(path)


def main():
    ap = argparse.ArgumentParser(description="定向发券 V1/V2 压测造数")
    ap.add_argument("--out", default="target/perf/coupon-task")
    ap.add_argument("--users", type=int, default=10000)
    ap.add_argument("--user-start", type=int, default=200001)
    ap.add_argument("--v1-template", type=int, default=880001)
    ap.add_argument("--v2-template", type=int, default=880002)
    ap.add_argument("--merchant-id", type=int, default=1)
    args = ap.parse_args()

    os.makedirs(args.out, exist_ok=True)
    users_sql = os.path.join(args.out, "seed-users.sql")
    coupons_sql = os.path.join(args.out, "coupons.sql")
    excel = os.path.join(args.out, "bench-%d.xlsx" % args.users)

    write_users(users_sql, args.user_start, args.users)
    write_coupons(coupons_sql, args.users, args.v1_template, args.v2_template,
                  args.merchant_id)
    write_excel(excel, args.user_start, args.users)

    print("out     = %s" % os.path.abspath(args.out))
    print("users   = %d-%d (%s)" % (args.user_start,
                                     args.user_start + args.users - 1, users_sql))
    print("coupons = V1 %d / V2 %d (%s)" % (args.v1_template, args.v2_template,
                                            coupons_sql))
    print("excel   = %s" % excel)


if __name__ == "__main__":
    main()
