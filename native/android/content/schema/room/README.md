# Room v1 schema export

The generated Android Host is not checked in. Both bootstrap scripts configure
Room's annotation processor to export its schema JSON into this directory.
The compiler-generated `dev.omniflow.omniflow.content.ContentDatabase/1.json`
must be reviewed and committed after a successful Android Gradle build;
do not hand-write a replacement for a generated identity hash.

This folder's existing `content_v1_reference.sql` is a separate host-side
contract fixture, **not** a database migration. Schema version 1 is a new
database. No destructive fallback or invented migration is enabled.
