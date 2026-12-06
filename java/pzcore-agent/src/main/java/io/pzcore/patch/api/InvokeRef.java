package io.pzcore.patch.api;

import java.lang.classfile.CodeElement;
import java.lang.classfile.instruction.InvokeInstruction;

public record InvokeRef(String owner, String name, String desc) {
    public static InvokeRef of(String owner, String name, String desc) {
        return new InvokeRef(owner, name, desc);
    }
    public boolean matches(CodeElement e) {
        return e instanceof InvokeInstruction i
            && owner.equals(i.owner().asInternalName())
            && name.equals(i.name().stringValue())
            && desc.equals(i.typeSymbol().descriptorString());
    }
}
