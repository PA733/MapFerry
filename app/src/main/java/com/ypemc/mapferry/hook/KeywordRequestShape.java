package com.ypemc.mapferry.hook;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;

import com.ypemc.mapferry.hook.NativeProto.Field;
import com.ypemc.mapferry.hook.NativeProto.Message;

/** Recognize only the reviewed first-page actions in the Maps 26.48/26.49 search protocol. */
final class KeywordRequestShape {
    enum Action { KEYBOARD, COMPLETION, RECENT }

    private KeywordRequestShape() {}

    static Action action(byte[] proto, int selectionType) {
        if (proto == null || proto.length == 0 || proto.length > 256 * 1024) return null;
        try {
            Message request = new Message(ByteBuffer.wrap(proto));
            Field text = request.single(1);
            if (text == null || !text.bytes(2).hasRemaining()) return null;
            Action action = source(request.message(19), selectionType);
            if (action == null) return null;
            for (Field field : request.fields) {
                if (!supported(field, action)) return null;
            }
            return action;
        } catch (IllegalArgumentException | BufferUnderflowException malformed) {
            return null;
        }
    }

    // The transport retains the user action and the element that produced it. The row
    // selection type is Maps' own distinction between text (3) and a cached place (2).
    private static Action source(Message origin, int selection) {
        long element = origin.message(4).integer(2, -1);
        long action = origin.integer(12, 0);
        long source = origin.integer(7, 0);
        long event = origin.integer(15, 0);
        if (selection == 1 && source == 89 && action == 0 && event == 48834 && element == 90077) {
            return Action.RECENT;
        }
        if (source != 0 || event != 0) return null;
        if (selection == 1 && action == 5 && element == 4988) return Action.KEYBOARD;
        if (action == 4 && (selection == 3 && element == 5361 || selection == 1 && element == 45545)) {
            return Action.COMPLETION;
        }
        return null;
    }

    private static boolean supported(Field field, Action action) {
        return switch (field.number) {
            case 1, 2, 11, 14, 15, 16, 19, 20, 32, 36, 37, 38, 39, 46, 47, 56, 64, 68, 76 -> field.type == 2;
            case 4, 8, 24, 43, 48, 62, 74, 75 -> field.type == 0;
            case 3, 31, 34 -> field.type == 0 && field.value == 0; // Offset or explicit viewport search.
            case 7 -> action == Action.COMPLETION && field.type == 0 && field.value == 1;
            case 12 -> field.type == 2 && (action == Action.COMPLETION || !field.data.hasRemaining());
            case 13, 35, 51, 58 -> defaultOptions(field.number, new Message(field.bytes(2)));
            // Categories, geographic constraints, routed searches, continuations and unknown extensions.
            default -> false;
        };
    }

    private static boolean defaultOptions(int group, Message options) {
        for (Field option : options.fields) {
            boolean accepted = switch (group) {
                case 13 -> option.number == 2 && option.type == 0 && option.value == 1;
                case 35 -> option.number == 6 && option.type == 2;
                case 51 -> option.number == 2 && option.type == 0 && option.value == 2
                        || option.number == 3 && option.type == 2;
                case 58 -> option.number >= 3 && option.number <= 5 && option.type == 0
                        && (option.value == 0 || option.value == 2);
                default -> false;
            };
            if (!accepted) return false;
        }
        return true;
    }
}
