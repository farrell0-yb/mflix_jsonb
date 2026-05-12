#!/usr/bin/env python


#############################################
#############################################


#  Our imports
#
import sys
   #
from typing import Any, Optional, Sequence;


#  Since this library is not part of the standard Python
#  set, put it in a try/except block.
#

try:
   from openai import OpenAI
except Exception:
   #
   #  pip install openai
   #
   print()
   print("ERROR: Required library (OpenAI) not found.")
   print(   "This library is required for retrieving text embeddings.")
   print()
   print()
   sys.exit(5)


#############################################
#############################################


#  Create our OpenAI client
#
def f_openAIClient(i_OPENAI_KEY)-> OpenAI:

   try:
      #  Some of the errors we might see
      #
      #  401  Bad / missing API key
      #  400  Invalid model ID, wrong model name
      #  429  Rate limit or quota exhausted
      #
      r_openAIClient = OpenAI(api_key=i_OPENAI_KEY)
   except Exception as e:
      print()
      print("ERROR: OpenAI connection attempt failed.")
      print("   " + str(e))
      print()
      print()
      sys.exit(7)

   return r_openAIClient


#############################################
#############################################


#  Other/supporting functions.
#

#  OpenAI requires that the string we seek to 
#  create a text embedding for doesn't have
#  these meta characters.
#
def f_stripfield(i_field: str) -> str:

   return i_field.replace("*", " ").replace("\n", " ")


def f_checkresp(i_resp: Any, i_dim: int = 1536) -> bool:

   try:
      l_data = getattr(i_resp, "data", None)
          #  
      if ((l_data is None) or (len(l_data) == 0)):
         print("ERROR: Generating an embedding 001.")
         return False
      if (len(l_data) > 1):
         print("ERROR: More than one embedding returned.")
         return False

      l_embedding = getattr(l_data[0], "embedding", None)
         #
      if (l_embedding is None):
         print("Error: Generating an embedding 002.")
         return False
      if (len(l_embedding) != i_dim):
         print(f"ERROR: Embedding length is not {i_dim}.")
         return False

      return True

   except Exception as e:
      print(f"ERROR: Validating embedding response, {e}.")
      return False


def f_createvector(i_list: list) -> str:

   l_return = "[" + ",".join(str(x) for x in i_list) + "]"
      #
   return l_return












