-- Base de la passerelle de signature. Elle n'est accessible qu'à elle : c'est ici qu'est la
-- trace des transactions exécutées, que personne d'autre ne doit pouvoir effacer.

-- Chaîne de configuration vérifiée depuis l'ancre. Les enveloppes sont gardées telles qu'elles
-- ont été reçues ; la chaîne est revérifiée en entier à chaque démarrage.
create table config_version (
    seq         integer     primary key,
    hash        char(64)    not null unique,
    envelope    bytea       not null,
    accepted_at timestamptz not null
);

create table config_approval (
    config_seq integer not null references config_version (seq),
    position   integer not null,
    envelope   bytea   not null,
    primary key (config_seq, position)
);

-- Une exécution par intention : c'est ce qui empêche d'exécuter deux fois la même.
create table execution (
    intent_hash       char(64)    primary key,
    state             text        not null,
    code              text,
    account_id        text        not null,
    address           char(42)    not null,
    key_ref           text        not null,
    network_id        text        not null,
    chain_id          bigint      not null,
    to_address        char(42)    not null,
    value_wei         numeric     not null,
    gas_limit         numeric     not null,
    nonce             numeric     not null,
    dossier           text        not null,
    confirmed_tx_hash char(66),
    created_at        timestamptz not null,
    updated_at        timestamptz not null
);

create index execution_pending on execution (address, chain_id) where state in ('RESERVED', 'SIGNED', 'BROADCAST');

-- Une tentative par transaction diffusée pour une exécution : la première, puis ses
-- remplacements (même nonce, frais plus élevés).
create table execution_attempt (
    intent_hash       char(64) not null references execution (intent_hash),
    attempt           integer  not null,
    max_fee           numeric  not null,
    max_priority_fee  numeric  not null,
    digest            char(64) not null,
    signed_tx         bytea,
    tx_hash           char(66),
    primary key (intent_hash, attempt)
);

-- Journal : une ligne par issue, avec son code.
create table journal (
    id      bigserial   primary key,
    at      timestamptz not null,
    event   text        not null,
    code    text        not null,
    subject text,
    detail  text
);
