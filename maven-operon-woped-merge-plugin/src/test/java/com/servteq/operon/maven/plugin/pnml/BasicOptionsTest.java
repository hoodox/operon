package com.hoodox.operon.maven.plugin.pnml;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.apache.maven.api.plugin.testing.InjectMojo;
import org.apache.maven.api.plugin.testing.MojoTest;
import org.junit.jupiter.api.Test;

/**
 * Test that the basic configuration options work
 * 
 * @author huac
 *
 */
@MojoTest
public class BasicOptionsTest {

    /**
     * Tests the merge of two files: bootstraps the mojo from a test pom and runs it
     */
    @Test
    @InjectMojo(goal = "generate", pom = "src/test/resources/test1-pom.xml")
    public void testMerge(OperonWopedMergeMojo operonMojo) throws Exception {
        assertNotNull(operonMojo);

        //execute the project
        operonMojo.execute();
    }

}
