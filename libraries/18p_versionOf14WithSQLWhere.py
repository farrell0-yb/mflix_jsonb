#!/usr/bin/env python


THIS_PROGRAM = "14p_testOpenAIClient.py"


####################################################################
####################################################################


#  Import libraries that are commonly part of the 
#  Python run time.

import os
import sys
   #
import json


#  Our custom libraries
#
import l_getConfig 
import l_getOpenAIClient


#  Import libraries that might not be so common
#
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


def f_promptUser() -> str:

   print("")
   print("Enter your lodging request (example: 'budget hotel near downtown')...")
   print("")
   return input("> ").strip()


def f_fetchResponse(i_openAIClient: OpenAI,
      i_MODEL_CHATCOMPLETION: str, i_prompt: str):

   #  This was the original prompt thaty came with the demo
   #  program.
   #
   #  As a "prompt", it invites creativity versus accuracy.
   #
   #  l_systemPrompt = (
   #     "You're a helpful assistant that helps to find lodging "
   #     "in San Francisco. "
   #     "Suggest three options. "
   #     "Return ONLY valid JSON in this format: "
   #     "[{\"name\":\"<hotel name>\","
   #     "\"description\":\"<description>\","
   #     "\"price\":<price>}]. "
   #     "Do not include any other text."
   #     )

   #  Here is a new prompt meant to increase accuracy.
   #
   #    l_systemPrompt = (
   #       "You are a factual assistant. "
   #       "Only recommend REAL, currently operating lodging properties "
   #       "located in San Francisco, California. "
   #       "If you are not confident that a property exists in the real world, "
   #       "DO NOT include it. "
   #       "Use only well-known, verifiable hotels. "
   #       "If you cannot find three real options with high confidence, "
   #       "return fewer than three. "
   #       "Return ONLY valid JSON in this exact format: "
   #       "[{\"name\":\"<real hotel name>\","
   #       "\"description\":\"<brief factual description>\","
   #       "\"price\":<approx nightly USD>}]. "
   #       "Do not include any commentary, disclaimers, or extra text."
   #       )

   #  And a WHERE clause including a SQL WHERE generation from the text.
   #
   l_systemPrompt = (
      "You will receive a user request for a vacation property listing. "
      "Here is the schema to my database,  "
      "   CREATE TABLE airbnb_listing  "
      "      (  "
      "      id                                           BIGINT NOT NULL,  "
      "      name                                         TEXT,  "
      "      description                                  TEXT,  "
      "      price                                        VARCHAR(10) NOT NULL,  "
      "      minimum_nights                               INTEGER NOT NULL,  "
      "      maximum_nights                               INTEGER NOT NULL,  "
      "      description_embedding                        VECTOR(1536),  "
      "      PRIMARY KEY ((id) HASH)  "
      "      )  "
      "      SPLIT INTO 32 TABLETS  "
      "      ;  "
      "   CREATE TABLE airbnb_listing_availability  "
      "      (  "
      "      id                                           BIGINT NOT NULL,  "
      "      id_to_listing                                BIGINT NOT NULL,  "
      "      id_to_reservation                            BIGINT NOT NULL,  "
      "      listing_date                                 DATE NOT NULL,  "
      "      if_is_available                              BOOLEAN NOT NULL,  "
      "      PRIMARY KEY ((id) HASH),  "
      "      CONSTRAINT fk_airbnb_listing  "
      "         FOREIGN KEY (id_to_listing)  "
      "         REFERENCES airbnb_listing (id)  "
      "      )  "
      "      SPLIT INTO 32 TABLETS  "
      "      ;  "
      "If you detect reference to dates or price, please generate a "
      "Yugabyte SQL where clause specifying the join condition between the two tables "
      "and any data range filters, if present, against listing_date, or the single "
      "date requested against listing_date. If there is a mention of price range, "
      "please use the price column "
      "I don't want filters againt any other columns. "
      "Please also return the original prompt, but without any of the text that was "
      "used to generate the where clause "
      "Return ONLY valid JSON in this exact format: "
      "[{\"where_clause\":\"<valid SQL where clause as described above>\","
      "\"clean_text\":<original text, minus stuff used in the where clause>}]. "
      "Do not include any commentary, disclaimers, or extra text."
      )

   l_response = i_openAIClient.chat.completions.create(
      model    = i_MODEL_CHATCOMPLETION,
      messages =[
         {"role": "system", "content": l_systemPrompt},
         {"role": "user",   "content": i_prompt      }
      ]
   )

   return l_response.choices[0].message.content


####################################################################
####################################################################


def f_processLoop(i_openAIClient, i_MODEL_CHATCOMPLETION):

   print()
   print("OpenAI Lodging Recommendation Demo")
   print("===================================================")

   while True:

      l_prompt = f_promptUser()

      if not (l_prompt):
         print()
         print("INFO: Null input received.")
         print("   Program terminating.")
         break

      print()
      print("INFO: Requesting recommendations...")

      l_result = f_fetchResponse(i_openAIClient,
         i_MODEL_CHATCOMPLETION, l_prompt)

      print("INFO: Response from Open AI...")
      print()

      try:
         l_items = json.loads(l_result)
            #
         for idx, item in enumerate(l_items, start=1):
            print(f"   Clean text... {item.get('clean_text')}")
            print(f"   SQL/WHERE.... {item.get('where_clause')}")
            print()
      except Exception as e:
         print()
         print("ERROR: Failed to parse JSON response")
         print(f"   DETAIL: {e}")
         print("   Raw response:")
         print(l_result)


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
   MODEL_CHATCOMPLETION = l_config.get   ("openai"  ,
      "MODEL_CHATCOMPLETION" , fallback="gpt-4").strip()


   ##############################
   #  Get our OpenAI client
   ##############################

   l_openAIClient = l_getOpenAIClient.f_openAIClient(OPENAI_KEY)
         #
   print()
   print("INFO: Got our OpenAI connection handle.")


   ##############################
   #  Run our main processing loop
   ##############################

   print("INFO: Processing...")

   f_processLoop(l_openAIClient, MODEL_CHATCOMPLETION)

   print()
   print()








