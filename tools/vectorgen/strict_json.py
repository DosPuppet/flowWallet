"""Vecteurs de la lecture JSON stricte."""

from custody import b64, strictjson

def strict_json_cases() -> list:
    cases = []

    def accept(name, text, expect, *, write_expect=True):
        data = text if isinstance(text, bytes) else text.encode("utf-8")
        assert strictjson.loads(data) == expect, name
        case = {"name": name, "input": b64.encode(data), "accept": True}
        if write_expect:
            case["expect"] = expect
        cases.append(case)

    def refuse(name, text):
        data = text if isinstance(text, bytes) else text.encode("utf-8")
        try:
            strictjson.loads(data)
        except strictjson.StrictJsonError:
            cases.append({"name": name, "input": b64.encode(data), "accept": False})
            return
        raise SystemExit(f"strict-json {name} : accepté par Python")

    accept("empty-object", "{}", {})
    accept("empty-array", "[]", [])
    accept("whitespace", ' \t\r\n{ "a" : [ 1 , 2 ] , "b" : { } } \n', {"a": [1, 2], "b": {}})
    accept("literals", '{"t":true,"f":false,"n":null}', {"t": True, "f": False, "n": None})
    accept("integers", '{"zero":0,"neg":-12,"max":9007199254740991,"min":-9007199254740991}', {"zero": 0, "neg": -12, "max": 9007199254740991, "min": -9007199254740991})
    accept("escapes", r'{"s":"\"\\\/\b\f\n\r\téé"}', {"s": "\"\\/\b\f\n\r\téé"})
    accept("utf8-raw", '{"s":"Chloé ✅ 👍"}', {"s": "Chloé ✅ 👍"})
    accept("surrogate-pair-escaped", r'{"s":"👍"}', {"s": "👍"})
    accept("empty-key", '{"":1}', {"": 1})
    accept("del-character", '{"s":"\x7f"}', {"s": "\x7f"})
    accept("line-separator-raw", '{"s":" "}', {"s": " "})
    accept("top-level-string", '"abc"', "abc")
    accept("top-level-integer", "42", 42)
    accept("nfc-and-nfd-are-distinct-keys", '{"é":1,"é":2}', {"é": 1, "é": 2})
    nested = []
    for _ in range(31):
        nested = [nested]
    # Sans valeur attendue : elle dépasserait la profondeur admise dans ce fichier lui-même.
    accept("depth-32", "[" * 32 + "]" * 32, nested, write_expect=False)
    accept("key-order-kept", '{"b":1,"a":2}', {"b": 1, "a": 2})

    refuse("empty", "")
    refuse("only-whitespace", "  ")
    refuse("duplicate-key", '{"a":1,"a":2}')
    refuse("duplicate-key-same-value", '{"a":1,"a":1}')
    refuse("duplicate-key-escaped", r'{"a":1,"a":2}')
    refuse("duplicate-key-nested", '{"x":{"a":1,"a":2}}')
    refuse("float", '{"a":1.5}')
    refuse("float-integral", '{"a":1.0}')
    refuse("exponent", '{"a":1e3}')
    refuse("exponent-upper", '{"a":1E3}')
    refuse("negative-zero", '{"a":-0}')
    refuse("leading-zero", '{"a":01}')
    refuse("plus-sign", '{"a":+1}')
    refuse("minus-alone", '{"a":-}')
    refuse("hex-number", '{"a":0x10}')
    refuse("too-large", '{"a":9007199254740992}')
    refuse("too-small", '{"a":-9007199254740992}')
    refuse("huge", '{"a":' + "9" * 400 + "}")
    refuse("nan", '{"a":NaN}')
    refuse("infinity", '{"a":Infinity}')
    refuse("negative-infinity", '{"a":-Infinity}')
    refuse("trailing-comma-object", '{"a":1,}')
    refuse("trailing-comma-array", "[1,]")
    refuse("missing-comma", '{"a":1 "b":2}')
    refuse("missing-colon", '{"a" 1}')
    refuse("missing-value", '{"a":}')
    refuse("single-quotes", "{'a':1}")
    refuse("unquoted-key", "{a:1}")
    refuse("comment", '{"a":1} // fin')
    refuse("comment-inside", '{/* x */"a":1}')
    refuse("trailing-text", '{"a":1} x')
    refuse("two-values", "{}{}")
    refuse("unterminated-object", '{"a":1')
    refuse("unterminated-array", "[1,2")
    refuse("unterminated-string", '{"a":"x}')
    refuse("control-character", '{"a":"x\ny"}')
    refuse("tab-in-string", '{"a":"x\ty"}')
    refuse("invalid-escape", r'{"a":"\x41"}')
    refuse("short-unicode-escape", r'{"a":"\u00e"}')
    refuse("unicode-escape-sign", r'{"a":"\u+0e9"}')
    refuse("unicode-escape-space", r'{"a":"\u 0e9"}')
    refuse("lone-high-surrogate", r'{"a":"\ud83d"}')
    refuse("lone-low-surrogate", r'{"a":"\udc4d"}')
    refuse("reversed-surrogates", r'{"a":"\udc4d\ud83d"}')
    refuse("lone-surrogate-in-key", r'{"\ud83d":1}')
    refuse("invalid-utf8", b'{"a":"\xff"}')
    refuse("overlong-utf8", b'{"a":"\xc0\xaf"}')
    refuse("utf8-encoded-surrogate", b'{"a":"\xed\xa0\x80"}')
    refuse("truncated-utf8", b'{"a":"\xe2\x82"}')
    refuse("bom", b"\xef\xbb\xbf{}")
    refuse("utf16", '{"a":1}'.encode("utf-16"))
    refuse("nul-byte-after", b"{}\x00")
    refuse("form-feed-whitespace", "\f{}")
    refuse("no-break-space-whitespace", " {}")
    refuse("depth-33", "[" * 33 + "]" * 33)
    refuse("depth-33-objects", '{"a":' * 33 + "1" + "}" * 33)
    refuse("depth-10000", "[" * 10000 + "]" * 10000)
    refuse("literal-uppercase", '{"a":TRUE}')
    refuse("literal-truncated", '{"a":nul}')
    refuse("undefined", '{"a":undefined}')
    return cases
