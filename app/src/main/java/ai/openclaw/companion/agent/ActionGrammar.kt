package ai.openclaw.companion.agent

/**
 * GBNF grammar (llama.cpp) that keeps the model's reply to exactly one action object:
 * `{"why":"...","action":"tap","id":12}`. A small model then can't ramble, chat or invent
 * an action; it can still pick a wrong id, which the loop checks.
 */
object ActionGrammar {

    const val GBNF = """root ::= "{" ws "\"why\":" ws why "," ws action ws "}"
action ::= tap | type | scroll | simple | open | done | ask | fail
tap ::= "\"action\":" ws "\"tap\"," ws "\"id\":" ws id
type ::= "\"action\":" ws "\"type\"," ws "\"id\":" ws id "," ws "\"text\":" ws text
scroll ::= "\"action\":" ws "\"scroll\"," ws "\"direction\":" ws ("\"up\"" | "\"down\"" | "\"left\"" | "\"right\"")
simple ::= "\"action\":" ws ("\"back\"" | "\"home\"" | "\"wait\"")
open ::= "\"action\":" ws "\"open\"," ws "\"app\":" ws short
done ::= "\"action\":" ws "\"done\"," ws "\"app\":" ws short "," ws "\"label\":" ws short
ask ::= "\"action\":" ws "\"ask\"," ws "\"question\":" ws text
fail ::= "\"action\":" ws "\"fail\"," ws "\"reason\":" ws text
why ::= "\"" char{0,120} "\""
short ::= "\"" char{1,60} "\""
text ::= "\"" char{0,200} "\""
char ::= [^"\\\x00-\x1F] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4})
id ::= [0-9] | [1-9] [0-9]{1,3}
ws ::= " "?
"""
}
