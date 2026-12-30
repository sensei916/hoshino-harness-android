"""CPU Cycles turntable for the optional desktop worker. Takes a self-contained, verified GLB."""
import bpy
import math
import os
import sys
from mathutils import Vector
path,folder,count=sys.argv[sys.argv.index('--')+1:]
count=int(count)
bpy.ops.wm.read_factory_settings(use_empty=True)
scene=bpy.context.scene
scene.world=bpy.data.worlds.new("Midnight")
scene.world.use_nodes=True
scene.world.node_tree.nodes.get('Background').inputs[0].default_value=(.11,.17,.32,1)
bpy.ops.import_scene.gltf(filepath=path)
mesh=[o for o in list(scene.objects) if o.type=='MESH']
low=Vector((1e10,)*3);high=-low
for o in mesh:
    for b in o.bound_box:
        p=o.matrix_world@Vector(b)
        low=Vector(map(min,zip(low,p)));high=Vector(map(max,zip(high,p)))
    mat=bpy.data.materials.new('Anodized alloy')
    mat.use_nodes=True
    shader=mat.node_tree.nodes.get('Principled BSDF')
    if o.data.color_attributes:
        node=mat.node_tree.nodes.new("ShaderNodeVertexColor")
        node.layer_name=o.data.color_attributes[0].name
        mat.node_tree.links.new(node.outputs['Color'],shader.inputs['Base Color'])
    else:shader.inputs['Base Color'].default_value=(.05,.6,.68,1)
    shader.inputs["Metallic"].default_value=.64
    shader.inputs["Roughness"].default_value=.26
    o.data.materials.clear();o.data.materials.append(mat)
center=(high+low)/2
radius=max((o.matrix_world@v.co-center).length for o in mesh for v in o.data.vertices)
def look(o):
    o.rotation_euler=(center-o.location).to_track_quat('-Z','Y').to_euler()
for p,color,power,size in [
        ((-2,-2,3),(1,.97,.92),245,2.5),((2.5,-.8,1.5),(.48,.78,1),140,2),
        ((-.5,2,2),(.48,1,.92),310,2),((1,-1,-2),(.55,.47,1),126,1.6)]:
    light=bpy.data.lights.new('Softbox','AREA')
    light.energy=power*radius*radius;light.shape='DISK';light.size=size*radius;light.color=color
    lamp=bpy.data.objects.new('Light',light);scene.collection.objects.link(lamp)
    lamp.location=center+Vector(p)*radius;look(lamp)
camera=bpy.data.objects.new('Lens',bpy.data.cameras.new('Lens'));scene.collection.objects.link(camera)
scene.camera=camera;camera.data.type='ORTHO';camera.data.ortho_scale=2.24*radius
scene.render.engine='CYCLES'
scene.cycles.device='CPU';scene.cycles.samples=32 if count==1 else 16;scene.cycles.use_denoising=False
scene.render.resolution_x=800;scene.render.resolution_y=800;scene.render.resolution_percentage=100
scene.render.film_transparent=True
scene.render.image_settings.file_format='PNG';scene.render.image_settings.color_mode='RGBA'
scene.render.use_persistent_data=True
for i in range(count):
    theta=math.tau*i/count+.62
    camera.location=center+Vector((3.5*math.cos(theta),3.5*math.sin(theta),1.25+.6*math.sin(theta*2)))*radius
    look(camera)
    scene.render.filepath=os.path.join(folder,'%04d.png'%(i+1))
    bpy.ops.render.render(write_still=True)
