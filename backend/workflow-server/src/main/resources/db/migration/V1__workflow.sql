-- Base du serveur de workflows. Elle ne contient aucun secret de signature : des objets signés
-- par les navigateurs, gardés tels que reçus, et l'état qui s'en déduit.

-- Copie locale de la chaîne de configuration. Une version n'y entre qu'après avoir été acceptée
-- par la passerelle.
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

-- Version initiale proposée, tant que la passerelle ne l'a pas acceptée (une seule ligne).
create table bootstrap_proposal (
    id            integer  primary key check (id = 1),
    hash          char(64) not null,
    envelope      bytea    not null,
    gateway_error text
);

-- Invitations à s'enrôler : le code n'est gardé que sous forme d'empreinte.
create table invitation (
    code_hash  char(64)    primary key,
    person_id  text        not null,
    created_by text        not null,
    created_at timestamptz not null,
    used_at    timestamptz
);

-- Demandes d'enrôlement reçues : une clé publique et la preuve qu'elle est détenue.
create table enrolment (
    id          bigserial   primary key,
    person_id   text        not null,
    envelope    bytea       not null,
    received_at timestamptz not null
);

-- Défis de connexion : à usage unique.
create table auth_challenge (
    challenge  text        primary key,
    expires_at timestamptz not null,
    used       boolean     not null default false
);

-- Sessions : le jeton n'est gardé que sous forme d'empreinte.
create table session (
    token_hash char(64)    primary key,
    person_id  text        not null,
    role       text        not null,
    expires_at timestamptz not null
);

-- Brouillons de configuration : modifiables, puis figés (signés par leur auteur), puis publiés.
create table draft (
    id         bigserial   primary key,
    status     text        not null,
    author     text        not null,
    content    text        not null,
    envelope   bytea,
    hash       char(64),
    seq        integer,
    error      text,
    created_at timestamptz not null,
    updated_at timestamptz not null
);

create table draft_approval (
    draft_id bigint not null references draft (id),
    signer   text   not null,
    envelope bytea  not null,
    primary key (draft_id, signer)
);

-- Transactions : l'intention signée et l'état qui se déduit des objets reçus ensuite.
create table tx (
    intent_hash  char(64)    primary key,
    envelope     bytea       not null,
    state        text        not null,
    creator      text        not null,
    exp          bigint      not null,
    failure_code text,
    tx_hash      char(66),
    created_at   timestamptz not null,
    updated_at   timestamptz not null
);

create table tx_validation (
    hash        char(64) primary key,
    intent_hash char(64) not null references tx (intent_hash),
    position    bigserial,
    envelope    bytea    not null
);

-- Annulation et ordre d'envoi : au plus un de chaque par transaction.
create table tx_object (
    intent_hash char(64) not null references tx (intent_hash),
    kind        text     not null,
    envelope    bytea    not null,
    primary key (intent_hash, kind)
);

-- Journal : qui a tenté quoi, et avec quelle issue.
create table audit (
    id      bigserial   primary key,
    at      timestamptz not null,
    actor   text,
    event   text        not null,
    code    text        not null,
    subject text,
    detail  text
);
