#!/usr/bin/env python3


THIS_PROGRAM = "75 - Unload embedded_movies"

OUT_FILE = "30 - embedded_movies.jsonl"


####################################################################
####################################################################

import sys
import os
import json
import configparser

try:
   import psycopg2
except ImportError:
   print()
   print("ERROR: Required library (psycopg2) not found.")
   print()
   sys.exit(4)


####################################################################
####################################################################


if __name__ == "__main__":

   ##############################
   #  Read properties.ini
   ##############################

   INI_PATH = os.path.join(os.path.dirname(__file__), "..", "properties.ini")
      #
   if not os.path.exists(INI_PATH):
      print(f"ERROR: properties.ini not found at {INI_PATH}")
      sys.exit(1)

   l_config = configparser.ConfigParser()
   l_config.read(INI_PATH)

   DB_HOST     = l_config.get   ("database", "DATABASE_HOST",     fallback="").strip()
   DB_PORT     = l_config.getint("database", "DATABASE_PORT",     fallback=5433)
   DB_NAME     = l_config.get   ("database", "DATABASE_NAME",     fallback="").strip()
   DB_USER     = l_config.get   ("database", "DATABASE_USER",     fallback="").strip()
   DB_PASSWORD = l_config.get   ("database", "DATABASE_PASSWORD", fallback="")


   ##############################
   #  Connect
   ##############################

   try:
      l_conn = psycopg2.connect(
         host             = DB_HOST,
         port             = DB_PORT,
         dbname           = DB_NAME,
         user             = DB_USER,
         password         = DB_PASSWORD,
         connect_timeout  = 10,
         application_name = THIS_PROGRAM
         )
      l_conn.autocommit = True
   except Exception as e:
      print(f"ERROR: Database connection failed: {e}")
      sys.exit(5)

   print()
   print("INFO: Got database connection.")


   ##############################
   #  Unload
   ##############################

   l_out_path = os.path.join(os.path.dirname(__file__), OUT_FILE)

   l_cursor = l_conn.cursor(
      name     = THIS_PROGRAM,
      withhold = True
      )
   l_cursor.execute(
      "SELECT doc, embedding "
      "FROM embedded_movies "
      "WHERE embedding IS NOT NULL "
      "ORDER BY id"
      )

   l_count = 0
      #
   with open(l_out_path, "w") as l_file:
      while True:
         l_row = l_cursor.fetchone()
            #
         if l_row is None:
            break

         l_doc = l_row[0]
         l_emb = l_row[1]

         #  psycopg2 returns vector as string "[0.1,0.2,...]"
         #  or as a list if pgvector adapter is registered.
         #
         if isinstance(l_emb, str):
            l_emb = json.loads(l_emb)

         l_doc["plot_embedding"] = l_emb

         l_file.write(json.dumps(l_doc) + "\n")
         l_count += 1

         if (l_count % 200 == 0):
            print(f"INFO: Rows written: {l_count}")

   l_cursor.close()
   l_conn.close()

   print(f"INFO: Done. Wrote {l_count} rows to {OUT_FILE}")
   print()
