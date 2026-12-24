package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.engine.ClickModel;
import dev.tkachuk.adnet.engine.JavaClickModel;
import dev.tkachuk.adnet.engine.ModelWeights;
import java.nio.file.Path;

/** The two programs that can score ads. */
public enum Scorers {
    JAVA {
        @Override
        public ClickModel modelOf(ModelWeights weights) {
            return new JavaClickModel(weights);
        }
    },
    CPP {
        @Override
        public ClickModel modelOf(ModelWeights weights) {
            String library = System.getProperty("adscore", "native/build/release/libadscore.so");
            return NativeScorer.load(Path.of(library).toAbsolutePath()).modelOf(weights);
        }
    };

    public abstract ClickModel modelOf(ModelWeights weights);
}
