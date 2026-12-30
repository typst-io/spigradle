/*
 * Copyright (c) 2026 Spigradle contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.typst.spigradle.core.detection

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Opcodes
import java.io.InputStream

private const val ONLY_HEADER = ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES

/**
 * Adds the class whose bytecode is in [input], which only has its header read.
 *
 * @throws RuntimeException if it isn't a class, or one of a newer Java than ASM knows
 */
fun DetectionContext.addClassFile(input: InputStream): DetectionContext {
    var context = this
    ClassReader(input).accept(SubclassDetector { context = context.addClassDef(it) }, ONLY_HEADER)
    return context
}

internal class SubclassDetector(
    private val onClass: (ClassDefinition) -> Unit,
) : ClassVisitor(Opcodes.ASM9) {
    override fun visit(
        version: Int,
        access: Int,
        name: String,
        signature: String?,
        superName: String?,
        interfaces: Array<String>?,
    ) {
        onClass(ClassDefinition.fromASM(access, name, superName, interfaces?.toSet() ?: emptySet()))
    }
}
