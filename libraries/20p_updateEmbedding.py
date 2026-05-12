#!/usr/bin/env python


THIS_PROGRAM = "20p_updateEmbeddings"


####################################################################
####################################################################

#  Import libraries that are commonly part of the 
#  Python run time.

import sys


#  Our custom libraries
#
import l_getConfig 
import l_getDBHandle
import l_getOpenAIClient


#  Import libraries that might not be so common
#
try:
   import psycopg2
except Exception:
   print()
   print("ERROR: Required library (psycopg2) not found.")
   print(   "This library is required for database connectivity.")
   print()
   print()
   sys.exit(4)

try:
   from openai import OpenAI
except Exception:
   #
   #  pip install openai 
   #
   print()
   print("ERROR: Required library (OpenAI) not found.")
   print(   "This library is required for retrieving "
      "text embeddings."
      )
   print()
   print()
   sys.exit(5)


####################################################################
####################################################################


#  This program is driven by a fetch loop into a given table.
#  
#  For each row, we run a singleton update.
#
def f_processLoop(i_DBHandle, i_openAIClient, i_MODEL_EMBEDDING,
      i_MODEL_DIM):

   i_DBHandle.autocommit = True
   i_DBHandle.cursor().execute("UPDATE embedded_movies SET embedding = NULL")
   print("INFO: Nulled out all existing embeddings.")

   l_select = (
      "SELECT id, doc->>'plot' "
      "FROM embedded_movies "
      "ORDER BY id"
      )
   l_update = (
      "UPDATE embedded_movies "
      "SET embedding = %s "
      "WHERE id = %s"
      )
      #
   l_loopcntr   = 0
   l_nullcntr   = 0
   l_baddata    = 0
   l_badupdate  = 0

   l_cursor = i_DBHandle.cursor(
      withhold   = True,
      name       = THIS_PROGRAM
      )
   l_cursor.execute(l_select)

   ##############################

   while True:

      #  Get next row in list
      #
      l_row = l_cursor.fetchone()
         #
      if (l_row is None):
         break

      l_loopcntr    += 1
         #
      l_id    = l_row[0]
      l_plot        = l_row[1]

      if (l_plot is None):
         l_nullcntr    += 1
      else:
         #  OpenAI requires that the string we seek to
         #  create a text embedding for doesn't have
         #  these meta characters.
         #
         l_stripfield = l_getOpenAIClient.f_stripfield(
            l_plot)
               #
         try:
            #  Some of the errors we might see
            #
            #  401  Bad / missing API key
            #  400  Invalid model ID, wrong model name
            #  429  Rate limit or quota exhausted
            #
            l_response = l_openAIClient.embeddings.create(
               model = MODEL_EMBEDDING,
               input = l_stripfield
               )
         except Exception as e:
            print("ERROR: OpenAI embeddings call failed for "
                 f"id={l_id}: {e}"
               )
            sys.exit(6)

         #  We have a response, is it valid
         #
         
         if (l_getOpenAIClient.f_checkresp(l_response,
               i_MODEL_DIM)):
            #
            #  We have what should be a valid embedding
            #
            l_embedding = l_response.data[0].embedding
               #
            l_vector    = l_getOpenAIClient.f_createvector(
               l_embedding)
            #
            #  Server side auto statement prepare is in place.
            #  And we set auto comiit above.
            #
            try:
               l_execute = i_DBHandle.cursor().execute(
                  l_update, (l_vector, l_id))
            except Exception as e:
               l_badupdate += 1
         else:
            #
            #  Not a valid embedding. Increment counter and
            #  move on.
            #
            l_baddata += 1


      #  Continue WHILE loop, go to get next row
      #
      if (l_loopcntr % 200 == 0):
         print(f"INFO: Total rows processed({l_loopcntr})  "
            f"NULL descriptions processed({l_nullcntr})  "
            f"Bad embedding values ({l_baddata})  "
            f"Bad update statement ({l_badupdate})"
            )


   ##############################

   l_cursor.close()
      #
   print(f"INFO: Total rows processed({l_loopcntr})  "
      f"NULL descriptions processed({l_nullcntr})  "
      f"Bad embedding values ({l_baddata})  "
      f"Bad update statement ({l_badupdate})"
      )

   return


####################################################################
####################################################################


#  Our program main
#

if __name__ == "__main__":
   

   ##############################
   #  Get our program config data
   ##############################

   l_config   = l_getConfig.f_configFile("../", "properties.ini")
      #
   OPENAI_KEY           = l_config.get   ("openai"  ,
      "OPENAI_API_KEY"       , fallback="").strip()
   MODEL_EMBEDDING      = l_config.get   ("openai"  ,
      "MODEL_EMBEDDING"      , fallback="text-embedding-ada-002"
      ).strip()
   MODEL_CHATCOMPLETION = l_config.get   ("openai"  ,
      "MODEL_CHATCOMPLETION" , fallback="gpt-4").strip()
   MODEL_DIM            = l_config.getint("openai",
      "MODEL_DIM"            , fallback=1536);

   DB_HOST              = l_config.get   ("database",
      "DATABASE_HOST"        , fallback="").strip()
   DB_PORT              = l_config.getint("database",
      "DATABASE_PORT"        , fallback=5433);
   DB_NAME              = l_config.get   ("database",
      "DATABASE_NAME"        , fallback="").strip();
   DB_USER              = l_config.get   ("database",
      "DATABASE_USER"        , fallback="").strip();
   DB_PASSWORD          = l_config.get   ("database",
      "DATABASE_PASSWORD"    , fallback="");


   ##############################
   #  Get our database connection handle
   ##############################

   l_DBHandle = l_getDBHandle.f_DBHandle(DB_HOST, DB_PORT, DB_NAME,
      DB_USER, DB_PASSWORD, THIS_PROGRAM)
         #
   print()
   print()
   print("INFO: Got our database connection handle.")


   ##############################
   #  Get our OpenAI client
   ##############################

   l_openAIClient = l_getOpenAIClient.f_openAIClient(OPENAI_KEY)
         #
   print("INFO: Got our OpenAI connection handle.")


   ##############################
   #  Run our main processing loop
   ##############################

   print("INFO: Processing...")
   print()
         #
   f_processLoop(l_DBHandle, l_openAIClient, MODEL_EMBEDDING,
      MODEL_DIM)

   print()
   print()







