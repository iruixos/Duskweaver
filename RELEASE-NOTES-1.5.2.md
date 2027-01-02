# Duskweaver 1.5.2

![Duskweaver 1.5.2 Release](assets/releases/duskweaver-1.5.2.png)

**Security update for Paper 26.4.1 and Java 25.** Tested on Paper build 88.

## Changes

- Public nightmare messages use “A player” when any online player cannot see the sleeper. Personal warnings check what the recipient can see.
- If someone repeatedly gets in and out of bed, Duskweaver announces the first omen and suppresses repeats in that world for ten seconds. Other worlds keep their own timers.

Encounter timing, saved cooldowns and rewards stay the same.

## Manual update

1. Stop Paper and back up the worlds, player data, plugin data and current JAR together.
2. Verify `Duskweaver-1.5.2.jar` and its signature. Replace the previous Duskweaver JAR and keep `Duskweaver-1.5.2.jar.sig` beside the new JAR in `plugins/`. Keep the existing data folder.
3. Restart Paper and check for `Duskweaver v1.5.2` in the console. Review any protection or recovery warnings before players join.

## Verify the download

Compare the SHA-256 fingerprint with a [trusted copy of the Duskweaver public key](https://github.com/iruixos/Courier/blob/9c3acd9e72a48994c1e4bde52da1ad06f9e169a1/src/main/resources/com/iruixos/courier/keys/Duskweaver.pem). The expected fingerprint of the DER key is `50815e34d861ed404509a9418e7c11dee0afcd44788f60800782d1ad7f83c9eb`. Use OpenSSL 3 for these checks.

```sh
openssl pkey -pubin -in Duskweaver.pem -outform DER | openssl dgst -sha256
openssl pkeyutl -verify -rawin -pubin -inkey Duskweaver.pem -sigfile Duskweaver-1.5.2.jar.sig -in Duskweaver-1.5.2.jar
```
