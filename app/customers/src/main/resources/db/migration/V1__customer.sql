create table customer (
    id uuid primary key,
    name varchar(200) not null,
    document varchar(14) not null,
    default_delivery_address_id uuid not null
);
