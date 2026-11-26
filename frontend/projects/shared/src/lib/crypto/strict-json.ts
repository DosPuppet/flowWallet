/**
 * Lecture JSON stricte (docs/PROTOCOL.md, section « JSON strict »).
 *
 * Par rapport à la RFC 8259, sont refusés : l'UTF-8 invalide et la marque d'ordre des octets,
 * les clés en double, tout nombre qui n'est pas un entier écrit de façon unique dans l'intervalle
 * ±(2^53 − 1), les demi-codets isolés dans les chaînes, une imbrication de plus de 32 niveaux et
 * tout texte après la valeur.
 *
 * `JSON.parse` ne convient pas : il garde en silence la dernière des clés en double et ne
 * distingue pas `1` de `1.0`. L'analyseur est donc écrit à la main, avec le même découpage que
 * celui de Java (`StrictJson.java`) ; `protocol/vectors/strict-json.json` vérifie que les
 * implémentations acceptent et refusent les mêmes entrées.
 */

export type JsonValue = string | number | boolean | null | JsonValue[] | JsonObject;

/** Objet JSON. Créé sans prototype : une clé `__proto__` est une clé comme une autre. */
export interface JsonObject {
  [key: string]: JsonValue;
}

/** L'entrée n'est pas du JSON strict. */
export class StrictJsonError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'StrictJsonError';
  }
}

/** Nombre maximal de tableaux et d'objets imbriqués. */
export const MAX_DEPTH = 32;

/** Vrai si la valeur est un objet JSON (ni tableau, ni `null`). */
export function isJsonObject(value: JsonValue | undefined): value is JsonObject {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** Lit des octets JSON stricts ; lève {@link StrictJsonError} sinon. */
export function parseStrictJson(data: Uint8Array): JsonValue {
  let text: string;
  try {
    // ignoreBOM: true laisse la marque d'ordre dans le texte, où l'analyseur la refuse.
    text = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(data);
  } catch {
    throw new StrictJsonError('UTF-8 invalide');
  }
  const parser = new Parser(text);
  parser.skipWhitespace();
  const value = parser.readValue(0);
  parser.skipWhitespace();
  if (parser.pos !== text.length) {
    throw parser.error('texte après la valeur');
  }
  return value;
}

class Parser {
  pos = 0;

  constructor(private readonly text: string) {}

  error(message: string): StrictJsonError {
    return new StrictJsonError(`${message} (position ${this.pos})`);
  }

  skipWhitespace(): void {
    while (this.pos < this.text.length) {
      const c = this.text[this.pos];
      if (c !== ' ' && c !== '\t' && c !== '\n' && c !== '\r') {
        return;
      }
      this.pos++;
    }
  }

  private peek(): string {
    if (this.pos >= this.text.length) {
      throw this.error('fin de texte inattendue');
    }
    return this.text[this.pos];
  }

  private expectLiteral<T>(literal: string, value: T): T {
    if (!this.text.startsWith(literal, this.pos)) {
      throw this.error('valeur inattendue');
    }
    this.pos += literal.length;
    return value;
  }

  readValue(depth: number): JsonValue {
    const c = this.peek();
    switch (c) {
      case '{':
        return this.readObject(depth);
      case '[':
        return this.readArray(depth);
      case '"':
        return this.readString();
      case 't':
        return this.expectLiteral('true', true);
      case 'f':
        return this.expectLiteral('false', false);
      case 'n':
        return this.expectLiteral('null', null);
      default:
        if (c === '-' || (c >= '0' && c <= '9')) {
          return this.readInteger();
        }
        throw this.error('valeur inattendue');
    }
  }

  private readObject(depth: number): JsonObject {
    if (depth >= MAX_DEPTH) {
      throw this.error('imbrication trop profonde');
    }
    this.pos++; // '{'
    const members: JsonObject = Object.create(null);
    this.skipWhitespace();
    if (this.peek() === '}') {
      this.pos++;
      return members;
    }
    for (;;) {
      this.skipWhitespace();
      if (this.peek() !== '"') {
        throw this.error('clé attendue');
      }
      const key = this.readString();
      if (key in members) {
        throw this.error('clé en double');
      }
      this.skipWhitespace();
      if (this.peek() !== ':') {
        throw this.error('« : » attendu');
      }
      this.pos++;
      this.skipWhitespace();
      members[key] = this.readValue(depth + 1);
      this.skipWhitespace();
      const c = this.peek();
      this.pos++;
      if (c === '}') {
        return members;
      }
      if (c !== ',') {
        throw this.error('« , » ou « } » attendu');
      }
    }
  }

  private readArray(depth: number): JsonValue[] {
    if (depth >= MAX_DEPTH) {
      throw this.error('imbrication trop profonde');
    }
    this.pos++; // '['
    const items: JsonValue[] = [];
    this.skipWhitespace();
    if (this.peek() === ']') {
      this.pos++;
      return items;
    }
    for (;;) {
      this.skipWhitespace();
      items.push(this.readValue(depth + 1));
      this.skipWhitespace();
      const c = this.peek();
      this.pos++;
      if (c === ']') {
        return items;
      }
      if (c !== ',') {
        throw this.error('« , » ou « ] » attendu');
      }
    }
  }

  private readString(): string {
    this.pos++; // guillemet ouvrant
    let out = '';
    for (;;) {
      const c = this.peek();
      this.pos++;
      if (c === '"') {
        break;
      }
      if (c < ' ') {
        throw this.error('caractère de contrôle dans une chaîne');
      }
      if (c !== '\\') {
        out += c;
        continue;
      }
      const escape = this.peek();
      this.pos++;
      switch (escape) {
        case '"':
        case '\\':
        case '/':
          out += escape;
          break;
        case 'b':
          out += '\b';
          break;
        case 'f':
          out += '\f';
          break;
        case 'n':
          out += '\n';
          break;
        case 'r':
          out += '\r';
          break;
        case 't':
          out += '\t';
          break;
        case 'u':
          out += this.readHex4();
          break;
        default:
          throw this.error('échappement inconnu');
      }
    }
    // Un demi-codet doit toujours aller par paire (haut puis bas).
    for (let i = 0; i < out.length; i++) {
      const unit = out.charCodeAt(i);
      if (unit >= 0xd800 && unit <= 0xdbff) {
        const low = out.charCodeAt(i + 1);
        if (!(low >= 0xdc00 && low <= 0xdfff)) {
          throw this.error('demi-codet isolé dans une chaîne');
        }
        i++;
      } else if (unit >= 0xdc00 && unit <= 0xdfff) {
        throw this.error('demi-codet isolé dans une chaîne');
      }
    }
    return out;
  }

  private readHex4(): string {
    const hex = this.text.slice(this.pos, this.pos + 4);
    if (!/^[0-9a-fA-F]{4}$/.test(hex)) {
      throw this.error('échappement \\u mal formé');
    }
    this.pos += 4;
    return String.fromCharCode(parseInt(hex, 16));
  }

  private readInteger(): number {
    const start = this.pos;
    if (this.text[this.pos] === '-') {
      this.pos++;
    }
    const digitsStart = this.pos;
    while (
      this.pos < this.text.length &&
      this.text[this.pos] >= '0' &&
      this.text[this.pos] <= '9'
    ) {
      this.pos++;
    }
    const digits = this.pos - digitsStart;
    if (digits === 0) {
      throw this.error('chiffre attendu');
    }
    if (digits > 1 && this.text[digitsStart] === '0') {
      throw this.error("zéro en tête d'un entier");
    }
    const next = this.text[this.pos];
    if (next === '.' || next === 'e' || next === 'E') {
      throw this.error('nombre non entier refusé');
    }
    const literal = this.text.slice(start, this.pos);
    if (literal === '-0') {
      throw this.error('« -0 » refusé');
    }
    // 2^53 − 1 s'écrit avec 16 chiffres : au-delà, inutile de convertir.
    const value = Number(literal);
    if (digits > 16 || !Number.isSafeInteger(value)) {
      throw this.error("entier hors de l'intervalle sûr");
    }
    return value;
  }
}
