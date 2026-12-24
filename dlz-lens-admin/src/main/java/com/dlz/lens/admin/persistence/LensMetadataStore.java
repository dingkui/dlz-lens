package com.dlz.lens.admin.persistence;

/** Minimal execution projection. A redelivered older revision must never overwrite a newer one. */
final class LensMetadataStore {
    final LensSqliteStore db;

    LensMetadataStore(LensSqliteStore db) {
        this.db = db;
        db.write(j -> j.update("""
                create table if not exists lens_execution(
                execution_id integer primary key, revision integer not null,
                event_count integer not null, completion text, hash_id blob unique not null)
                """));
    }

    boolean project(LensEventStore events, LensEventStore.Work work) {
        int count = 0;
        String completion = null;
        long after = 0;
        while (after < work.revision()) {
            var page = events.page(work, after, 100);
            if (page.isEmpty()) throw new IllegalStateException("Missing facts for pending execution");
            for (var row : page) {
                if ("EVENT".equals(row.kind())) count++;
                else completion = row.payload();
                after = row.sequence();
            }
        }
        return apply(work,count,completion);
    }

    private boolean apply(LensEventStore.Work work, int count, String completion) {
        return db.write(j -> j.update("""
                insert into lens_execution values(?,?,?,?,?)
                on conflict(hash_id) do update set execution_id=excluded.execution_id,revision=excluded.revision,
                event_count=excluded.event_count,completion=excluded.completion
                where excluded.revision>lens_execution.revision
                """,work.execution(),work.revision(),count,completion,LensEventStore.binary(work.hash())) == 1);
    }
}
