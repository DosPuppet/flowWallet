"""Vecteurs de la couche Ethereum : transferts EIP-1559 signés par eth-account."""

import hashlib

from .base import DEMO_RECIPIENT

def eip1559_cases() -> dict:
    """Transactions EIP-1559 signées par eth-account : la référence indépendante de web3j.

    eth-account signe de façon déterministe (RFC 6979) : ces vecteurs sont stables.
    """
    from eth_account import Account
    from eth_account.typed_transactions import TypedTransaction
    from eth_utils import to_checksum_address

    order = 0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141
    private_key = hashlib.sha256(b"flowWallet eip1559 test key").digest()
    account = Account.from_key(private_key)
    cases = []

    def add(name, description, *, chain_id=31337, nonce=0, tip=10**9, max_fee=3 * 10**9, value=25 * 10**16):
        fields = {
            "type": 2, "chainId": chain_id, "nonce": nonce, "maxPriorityFeePerGas": tip,
            "maxFeePerGas": max_fee, "gas": 21000, "to": to_checksum_address(DEMO_RECIPIENT),
            "value": value, "data": b"", "accessList": [],
        }
        signed = account.sign_transaction(fields)
        assert signed.s <= order // 2
        cases.append({
            "name": name,
            "description": description,
            "chainId": chain_id,
            "nonce": str(nonce),
            "maxPriorityFeePerGas": str(tip),
            "maxFeePerGas": str(max_fee),
            "gasLimit": "21000",
            "to": DEMO_RECIPIENT,
            "valueWei": str(value),
            "digest": TypedTransaction.from_dict(fields).hash().hex(),
            "signature": (signed.r.to_bytes(32, "big") + signed.s.to_bytes(32, "big")).hex(),
            "signatureHighS": (signed.r.to_bytes(32, "big") + (order - signed.s).to_bytes(32, "big")).hex(),
            "yParity": signed.v,
            "rawTransaction": signed.raw_transaction.hex(),
            "hash": signed.hash.hex(),
        })

    add("local-first", "Premier transfert sur le nœud local : 0,25 ETH.")
    add("local-nonce-7", "Nonce 7, frais plus élevés.", nonce=7, tip=2 * 10**9, max_fee=90 * 10**9)
    add("sepolia", "Même transfert sur Sepolia (chainId 11155111).", chain_id=11155111, nonce=3)
    add("zero-value", "Montant nul.", value=0)
    add("large-value", "Montant de 1 000 000 ETH.", value=10**24)
    # Nonces choisis pour que r, puis s, commencent par un octet nul : le remplissage à 32 octets compte.
    add("short-r", "r commence par un octet nul.", nonce=194)
    add("short-s", "s commence par un octet nul.", nonce=246)
    assert cases[-2]["signature"].startswith("00") and cases[-1]["signature"][64:].startswith("00")

    return {
        "description": "Transferts EIP-1559 signés par eth-account. « signature » est r || s en hexadécimal ; « signatureHighS » est la même signature avec s dans la moitié haute, telle qu'un HSM peut la rendre. Clé de test publique : elle ne protège rien.",
        "privateKey": private_key.hex(),
        "publicKey": "04" + account._key_obj.public_key.to_bytes().hex(),
        "address": account.address.lower(),
        "cases": cases,
    }
