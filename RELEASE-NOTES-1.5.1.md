# Duskweaver 1.5.1

![Duskweaver 1.5.1 Release](assets/releases/duskweaver-1.5.1.png)

**Signed release.** [iruixos Courier](https://github.com/iruixos/Courier) can verify this JAR with Duskweaver’s public key before staging it. Gameplay, commands, settings and saved data are unchanged from 1.5.0.

## Installation

For **Paper 26.4.1** on **Java 25**. Back up your server and stop Paper before a manual update. Replace the previous JAR with `Duskweaver-1.5.1.jar` and keep `Duskweaver-1.5.1.jar.sig` beside it in `plugins/`. Keep your existing data and configuration. Start Paper and check `/version Duskweaver`.

The detached signature covers the exact JAR. The release includes the public key `Duskweaver.pem` and `SHA256SUMS`. Keep the public key, source ZIP and checksum file outside the plugin directory.

## Verify the download

Compare the public key’s SHA-256 fingerprint in DER format with a [trusted copy of the Duskweaver public key](https://github.com/iruixos/Courier/blob/9c3acd9e72a48994c1e4bde52da1ad06f9e169a1/src/main/resources/com/iruixos/courier/keys/Duskweaver.pem). The expected fingerprint is `50815e34d861ed404509a9418e7c11dee0afcd44788f60800782d1ad7f83c9eb`.

```sh
openssl pkey -pubin -in Duskweaver.pem -outform DER | openssl dgst -sha256
openssl pkeyutl -verify -rawin -pubin -inkey Duskweaver.pem -sigfile Duskweaver-1.5.1.jar.sig -in Duskweaver-1.5.1.jar
```
