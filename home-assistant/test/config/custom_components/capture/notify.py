"""Writes notifications to the log, for run.py to read."""

import json
import logging

from homeassistant.components.notify import BaseNotificationService


def get_service(hass, config, discovery_info=None):
    return CaptureService()


class CaptureService(BaseNotificationService):
    def send_message(self, message="", **kwargs):
        logging.getLogger(__name__).warning(
            "NOTICE %s", json.dumps([kwargs.get("title"), message])
        )
