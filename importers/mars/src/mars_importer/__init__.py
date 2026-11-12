"""Convert MARS logger recordings into the project's dataset format."""

from mars_importer.convert import convert
from mars_importer.recording import MarsFormatError, MarsRecording

__all__ = ["MarsFormatError", "MarsRecording", "convert"]
