# Upload script

Some mods can't be downloaded by a program, so a copy is kept in `vendor/<hash>/<file name>`
on the CDN. This [Bunny Edge Script](https://docs.bunny.net/docs/edge-scripting-overview) lets
people add those copies without having the storage zone's password. Each person has a token
of their own.

A token can only add `.jar` and `.zip` files of up to 150 MB whose contents have the hash in
their path. It can't change or delete a good file, and it can't touch the manifests, the pack
files or `packages.json`: only the workflow of the modpack repository uploads those.

Everything that is uploaded is public.

## Setting it up

In the Bunny dashboard:

1. Make a new standalone script under **Edge Platform > Scripting**, and replace its code with
   [`upload.ts`](upload.ts).
2. Connect the storage zone to the script. That adds `STORAGE_ACCESS_KEY`, `STORAGE_HOSTNAME`,
   `STORAGE_REGION` and `STORAGE_ZONE`.
3. Add a token for each person, as below, and publish the script.
4. Put the script's address in `uploadUrl` in the modpack repository's `config.json`. The
   address is not a secret.

To try it without touching the live folder, add the environment variable `VENDOR_PATH` with the
value `sklauncher-test/vendor`. Remove it afterwards.

## People

`python3 upload-script/new_token.py <name>` makes a token. It prints a secret to add in Bunny,
which is only a hash, and the token to give to the person. Tokens never go in a repository. The
person fills theirs in under **Tools > Upload Settings** in Creator Tools, or sets it as
`PACKS_UPLOAD_TOKEN` for `packs.py`.

To remove a person, delete their `UPLOAD_TOKEN_<NAME>` in Bunny and publish the script again. To replace
a token, make a new one with the same name. The script's log has the name of the person for
every upload.

## Changing it

`deno task test`, in this folder, runs the tests against a storage zone of their own. The
script is not deployed automatically: paste the new `upload.ts` in the dashboard.
