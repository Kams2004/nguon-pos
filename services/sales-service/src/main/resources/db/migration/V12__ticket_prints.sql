-- Every time a ticket was printed on paper at a till: the first print and
-- each reprint, by whom, on which till and gate, and why for a reprint.
-- A reprint without a new sale is how a cashier could take money without
-- recording it: they are all kept, counted, and reported.
CREATE TABLE ticket_print (
    print_id         UUID NOT NULL,
    ticket_id        UUID NOT NULL,
    ticket_number    VARCHAR(100),
    transaction_id   UUID NOT NULL,
    establishment_id UUID NOT NULL,
    gate_id          UUID NOT NULL,
    terminal_id      UUID NOT NULL,
    device_label     VARCHAR(200),
    user_id          UUID NOT NULL,
    user_name        VARCHAR(200),
    print_no         INTEGER NOT NULL,
    reprint          BOOLEAN NOT NULL,
    reason           VARCHAR(300),
    printed_at       TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (print_id, ticket_id)
);
CREATE INDEX idx_ticket_print_reprints ON ticket_print (establishment_id, printed_at) WHERE reprint;
CREATE INDEX idx_ticket_print_transaction ON ticket_print (transaction_id);
