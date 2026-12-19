# Security

## Reporting a problem

Please report vulnerabilities privately through **Security > Report a vulnerability** on
this repository, not in a public issue.

## What Tumble protects against, and what it doesn't

- Every REST request needs a random 128-bit token. It can be replaced on the phone.
- The token, port and shared sensors can't be changed or read over REST.
- REST can't read other files on the phone or run commands.
- **REST and the webhook normally use plain HTTP.** Anyone who can watch your network
  traffic can read the token. Use a network you trust, and never forward the port to the
  internet.
- **The token is trusted with the webhook URL.** Someone who has it can read the URL,
  including a Home Assistant webhook ID, and send events elsewhere. If a token leaks,
  replace the webhook ID too.
- **Old phones no longer get security updates.** Consider blocking the phone's internet
  access at your router; Tumble only needs to reach your webhook.
