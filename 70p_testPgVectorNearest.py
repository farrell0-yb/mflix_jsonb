#!/usr/bin/env python


THIS_PROGRAM = "15p_testPgVectorNearest.py"


####################################################################
####################################################################


#  Import libraries that are commonly part of the
#  Python run time.
#

import sys
import time


#  Our custom libraries
#
import l_getConfig
import l_getOpenAIClient
import l_getDBHandle


####################################################################
####################################################################


def f_promptUser() -> str:

   print()
   print("Enter your search text (press ENTER to quit)... ")
   print()

   return input("> ").strip()


   ##############################


def f_getEmbedding(i_openAIClient, i_MODEL_EMBEDDING: str,
      i_text: str) -> list:

   l_stripfield = l_getOpenAIClient.f_stripfield(i_text)

   l_response = i_openAIClient.embeddings.create(
      model = i_MODEL_EMBEDDING,
      input = l_stripfield
   )

   if not (l_getOpenAIClient.f_checkresp(l_response)):
      print()
      print("ERROR: Embedding response failed validation.")
      print()
         #
      return []
   else:
      return l_response.data[0].embedding


   ##############################


def f_fetchNearest(i_DBHandle, i_vector: list,
      i_limit: int = 5) -> list:

   l_vector = l_getOpenAIClient.f_createvector(i_vector)

   l_select = """
   SELECT
      title,
      doc->>'plot' AS plot,
      1 - (embedding <=> (%s)::vector) AS similarity
   FROM embedded_movies
   WHERE embedding IS NOT NULL
   ORDER BY embedding <=> (%s)::vector
   LIMIT %s
   """

   with i_DBHandle.cursor() as l_cursor:
      l_cursor.execute(l_select, (l_vector, l_vector, int(i_limit)))

      return l_cursor.fetchall()


####################################################################
####################################################################


def f_processLoop(i_openAIClient, i_DBHandle,
      i_MODEL_EMBEDDING: str):

   print("Yugabyte + pgvector Nearest Neighbor Demo")
   print("===================================================")
   print()

   while True:

      l_prompt = f_promptUser()

      if not (l_prompt):
         print()
         print("INFO: Null input received.")
         print("   Program terminating.")
         print()
         break

      l_timezero = time.perf_counter()

      l_embedding = f_getEmbedding(i_openAIClient,
         i_MODEL_EMBEDDING, l_prompt)

      if not (l_embedding):
         print()
         print("ERROR: No embedding returned.")
         print()
         continue

      l_rows = f_fetchNearest(i_DBHandle, l_embedding, 5)

      l_elapsedms = int((time.perf_counter() - l_timezero) * 1000)

      print()
      print(f"INFO: Top {len(l_rows)} nearest movies")
      print(f"INFO: Elapsed time: {l_elapsedms} ms")
      print()

      if not (l_rows):
         print("INFO: No rows returned.")
         print()
         continue

      for idx, row in enumerate(l_rows, start=1):

         l_title      = row[0]
         l_plot       = row[1]
         l_similarity = row[2]

         print(f"{idx}. {l_title}")
         print(f"   Similarity : {float(l_similarity):.6f}"
            if (l_similarity is not None) else
               "   Similarity : null")
         print(f"   Plot       : {l_plot}")
         print()


####################################################################
####################################################################


#  Our program main
#

if __name__ == "__main__":

   ##############################
   #  Get our program config data
   ##############################

   l_config   = l_getConfig.f_configFile("../", "properties.ini")
      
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
   print("INFO: Got our database connection handle.")


   ##############################
   #  Get our OpenAI client
   ##############################

   l_openAIClient = l_getOpenAIClient.f_openAIClient(OPENAI_KEY)
         #
   print("INFO: Got our OpenAI connection handle.")


   ##############################
   #  Processing loop
   ##############################

   print()
   print("INFO: Processing...")
   print()

   f_processLoop(l_openAIClient, l_DBHandle, MODEL_EMBEDDING)

   print()
   print()



