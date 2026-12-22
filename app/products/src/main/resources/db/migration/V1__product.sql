create table product (
    sku varchar(64) primary key,
    name varchar(200) not null,
    description varchar(2000) not null,
    category varchar(200) not null,
    weight numeric(19, 4) not null,
    length numeric(19, 4) not null,
    width numeric(19, 4) not null,
    height numeric(19, 4) not null,
    status varchar(16) not null
);
