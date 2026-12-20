# Security

## Reporting a problem

Please report vulnerabilities privately through **Security > Report a vulnerability** on
this repository, not in a public issue.

## What Tumble protects against, and what it doesn't

- Every REST request needs a random 128-bit token. It can be replaced on the phone.
- The token, port and choice of shared sensors can't be changed over REST, and the token
  can't be read. `GET /sensors` lists every sensor, with readings only from the shared ones.
- **Without a screen lock, anyone holding the phone can read the token.** Use a phone with
  nothing else on it.
- REST can't read other files on the phone or run commands.
- **REST and the webhook normally use plain HTTP.** Anyone who can watch your network
  traffic can read the token. Use a network you trust, and never forward the port to the
  internet.
- **The token is trusted with the webhook URL.** Someone who has it can read the URL,
  including a Home Assistant webhook ID, and send events elsewhere. If a token leaks,
  replace the webhook ID too. They can also use the phone to find out which other addresses
  on your network answer, by changing the URL and reading `last_error`.
- **Old phones no longer get security updates.** Consider blocking the phone's internet
  access at your router; Tumble only needs to reach your webhook.
